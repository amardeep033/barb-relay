package com.barbrelay.core.endpoint;

import com.barbrelay.core.application.Application;
import com.barbrelay.core.auth.access.ResourceAccess;
import com.barbrelay.core.common.crypto.SecretEncryption;
import com.barbrelay.core.common.dto.PageResult;
import com.barbrelay.core.common.search.ListSearch;
import com.barbrelay.core.endpoint.dto.AdminEndpointUpdate;
import com.barbrelay.core.endpoint.dto.EndpointConfiguration;
import com.barbrelay.core.endpoint.dto.EndpointSettings;
import com.barbrelay.core.endpoint.dto.IssuedEndpoint;
import com.barbrelay.core.endpoint.dto.RegisterEndpoint;
import com.barbrelay.core.endpoint.dto.UpdateEndpoint;
import com.barbrelay.core.endpoint.dto.WebhookEndpoint;
import com.barbrelay.core.eventtype.EventType;
import com.barbrelay.core.eventtype.EventTypeRepository;
import com.barbrelay.core.workspace.AuditLogs;
import java.net.URI;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static com.barbrelay.core.common.search.ListSearch.activationFilter;

@Service
@Transactional(readOnly = true)
public class EndpointService {
    private final EndpointRepository endpoints;
    private final EventTypeRepository eventTypes;
    private final ResourceAccess access;
    private final SecretEncryption encryption;
    private final AuditLogs audit;
    private final boolean allowLoopback;

    public EndpointService(EndpointRepository endpoints, EventTypeRepository event_types, ResourceAccess access,
            SecretEncryption encryption, AuditLogs audit,
            @Value("${app.webhook.allow-loopback:false}") boolean allowLoopback) {
        this.endpoints = endpoints;
        this.eventTypes = event_types;
        this.access = access;
        this.encryption = encryption;
        this.audit = audit;
        this.allowLoopback = allowLoopback;
    }

    @Transactional
    public IssuedEndpoint registerEndpoint(UUID app_id, RegisterEndpoint request) {
        access.lockedApplication(app_id);
        validateUrl(request.url());
        var subscriptions = eventTypes.findAllById(request.eventTypeIds());
        if (subscriptions.size() != request.eventTypeIds().size()) {
            throw notFound("Event type");
        }
        if (subscriptions.stream().anyMatch(event -> !event.getApplicationId().equals(app_id))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "All event types must belong to this application");
        }
        var endpoint = new Endpoint(app_id, request.url(), request.description(), new HashSet<>(subscriptions));
        String name = request.name() == null ? URI.create(request.url()).getHost() : request.name();
        if (name.isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Endpoint name cannot be blank");
        endpoint.updateName(name.strip().substring(0, Math.min(120, name.strip().length())));
        var config = request.configuration() == null ? EndpointConfiguration.defaults() : request.configuration();
        endpoint.configure(config.enabled(), config.rateLimitPerSecond(), config.concurrencyLimit(), config.timeoutMs(),
                config.maxAttempts());
        endpoints.saveAndFlush(endpoint);
        return issueSigningSecret(endpoint, true);
    }

    public WebhookEndpoint getEndpoint(UUID app_id, UUID endpoint_id) {
        requireApplication(app_id);
        return WebhookEndpoint.from(endpoints.findByIdAndApplicationId(endpoint_id, app_id)
                .orElseThrow(() -> notFound("Endpoint")));
    }

    @Transactional
    public IssuedEndpoint rotateSigningSecret(UUID app_id, UUID endpoint_id) {
        access.lockedApplication(app_id);
        var endpoint = endpoints.findByIdAndApplicationId(endpoint_id, app_id)
                .orElseThrow(() -> notFound("Endpoint"));
        return issueSigningSecret(endpoint, false);
    }

    @Transactional
    public WebhookEndpoint updateEndpoint(UUID app_id, UUID endpoint_id, UpdateEndpoint request) {
        access.lockedApplication(app_id);
        var endpoint = endpoints.findByIdAndApplicationId(endpoint_id, app_id).orElseThrow(() -> notFound("Endpoint"));
        if (request.name() != null) {
            if (request.name().isBlank())
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Endpoint name cannot be blank");
            audit.changed(app_id, "endpoints", endpoint_id, "name", endpoint.getName(), request.name().strip());
            endpoint.updateName(request.name().strip());
        }
        if (request.hasDescription())
            endpoint.updateDescription(request.description());
        if (request.configuration() != null) {
            var config = request.configuration();
            return updateEndpointSettings(app_id, endpoint_id,
                    new EndpointSettings(null, null,
                            new EndpointConfiguration(endpoint.isEnabled(), config.rateLimitPerSecond(),
                                    config.concurrencyLimit(), config.timeoutMs(), config.maxAttempts())));
        }
        return WebhookEndpoint.from(endpoint);
    }

    @Transactional
    public WebhookEndpoint adminEndpointUpdate(UUID app_id, UUID endpoint_id, AdminEndpointUpdate request) {
        access.lockedApplication(app_id);
        access.workspaceAdmin(app_id);
        updateEndpointSettings(app_id, endpoint_id, new EndpointSettings(request.url(), request.eventTypeIds(), null));
        var endpoint = endpoints.findByIdAndApplicationId(endpoint_id, app_id).orElseThrow(() -> notFound("Endpoint"));
        if (request.active() != null) {
            audit.changed(app_id, "endpoints", endpoint_id, "is_active", endpoint.isEnabled(), request.active());
            endpoint.setActive(request.active());
        }
        return WebhookEndpoint.from(endpoint);
    }

    public PageResult<WebhookEndpoint> listEndpoints(UUID app_id, String searchQuery, String status, Pageable page) {
        requireApplication(app_id);
        var spec = ListSearch.<Endpoint>scoped("applicationId", app_id, searchQuery, "name", "url", "description");
        spec = activationFilter(spec, status, "enabled");
        var endpoint_page = endpoints.findAll(spec, page);
        if (!endpoint_page.isEmpty()) {
            endpoints.findPageWithEventTypes(app_id, endpoint_page.getContent().stream().map(Endpoint::getId).toList());
        }
        return PageResult.from(endpoint_page.map(WebhookEndpoint::from));
    }

    private WebhookEndpoint updateEndpointSettings(UUID app_id, UUID endpoint_id, EndpointSettings request) {
        access.lockedApplication(app_id);
        var endpoint = endpoints.findByIdAndApplicationId(endpoint_id, app_id).orElseThrow(() -> notFound("Endpoint"));
        if (request.url() != null) {
            validateUrl(request.url());
            if (!endpoint.getUrl().equals(request.url())) {
                access.workspaceAdmin(app_id);
                audit.write(app_id, "endpoints", endpoint_id, "ENDPOINT_UPDATED",
                        Map.of("field", "url", "old", endpoint.getUrl(), "new", request.url()));
                endpoint.updateUrl(request.url());
            }
        }
        if (request.eventTypeIds() != null) {
            var subscriptions = eventTypes.findAllById(request.eventTypeIds());
            if (subscriptions.size() != request.eventTypeIds().size())
                throw notFound("Event type");
            if (subscriptions.stream().anyMatch(type -> !type.getApplicationId().equals(app_id)))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "All event types must belong to this application");
            var old = endpoint.getEventTypes().stream().map(EventType::getId).sorted().toList();
            var next = subscriptions.stream().map(EventType::getId).sorted().toList();
            if (!old.equals(next)) {
                access.workspaceAdmin(app_id);
                audit.write(app_id, "endpoints", endpoint_id, "EVENT_TYPE_MAPPINGS_UPDATED",
                        Map.of("field", "eventTypeIds", "old", old, "new", next));
                endpoint.updateSubscriptions(new HashSet<>(subscriptions));
            }
        }
        var config = request.configuration();
        if (config != null) {
            if (endpoint.isEnabled() != config.enabled()) {
                access.workspaceAdmin(app_id);
                audit.changed(app_id, "endpoints", endpoint_id, "is_active", endpoint.isEnabled(), config.enabled());
            }
            var before = configurationAudit(endpoint);
            var after = Map.of("rateLimitPerSecond", config.rateLimitPerSecond(), "concurrencyLimit",
                    config.concurrencyLimit(), "timeoutMs", config.timeoutMs(), "maxAttempts", config.maxAttempts());
            if (!before.equals(after))
                audit.write(app_id, "endpoints", endpoint_id, "CONFIG_UPDATED", Map.of("old", before, "new", after));
            endpoint.configure(config.enabled(), config.rateLimitPerSecond(), config.concurrencyLimit(),
                    config.timeoutMs(), config.maxAttempts());
        }
        return WebhookEndpoint.from(endpoint);
    }

    private Map<String, Integer> configurationAudit(Endpoint endpoint) {
        return Map.of("rateLimitPerSecond", endpoint.getRateLimitPerSecond(), "concurrencyLimit",
                endpoint.getConcurrencyLimit(), "timeoutMs", endpoint.getTimeoutMs(), "maxAttempts",
                endpoint.getMaxAttempts());
    }

    private IssuedEndpoint issueSigningSecret(Endpoint endpoint, boolean initial) {
        String signing_secret = encryption.generateSecret();
        endpoint.rotateSigningSecret(encryption.encrypt(signing_secret, endpoint.getId()));
        audit.write(endpoint.getApplicationId(), "endpoints", endpoint.getId(),
                initial ? "CREATED" : "SIGNING_CREDENTIAL_ROTATED",
                Map.of("rotation", endpoint.getSigningSecretVersion()));
        return new IssuedEndpoint(WebhookEndpoint.from(endpoint), signing_secret);
    }

    private Application requireApplication(UUID app_id) {
        return access.application(app_id);
    }

    private static ResponseStatusException notFound(String resource) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, resource + " not found");
    }

    private void validateUrl(String url) {
        try {
            var uri = URI.create(url);
            String host = uri.getHost();
            if (!uri.isAbsolute() || host == null || uri.getUserInfo() != null || uri.getFragment() != null
                    || host.contains("%")) {
                throw new IllegalArgumentException();
            }
            String normalized = host.toLowerCase(Locale.ROOT);
            String unwrapped = normalized.replace("[", "").replace("]", "");
            boolean localTest = allowLoopback && (unwrapped.equals("127.0.0.1") || unwrapped.equals("::1"));
            boolean directIp = unwrapped.contains(":") || unwrapped.matches("[0-9.]+") || unwrapped.matches("0x[0-9a-f]+");
            boolean localhost = normalized.replaceAll("\\.$", "").equals("localhost")
                    || normalized.replaceAll("\\.$", "").endsWith(".localhost");
            if (localTest) {
                if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                        || uri.getPort() == 0 || uri.getPort() > 65535) throw new IllegalArgumentException();
            } else if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getPort() != -1 && uri.getPort() != 443
                    || directIp || localhost) throw new IllegalArgumentException();
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "URL must use HTTPS on port 443 with a public hostname, without credentials or fragment");
        }
    }

    @Transactional
    public void deleteEndpoint(UUID app_id, UUID endpoint_id) {
        access.lockedApplication(app_id);
        endpoints.findByIdAndApplicationId(endpoint_id, app_id).orElseThrow(() -> ResourceAccess.notFound("Endpoint"))
                .softDelete();
    }

}
