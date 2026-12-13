package com.barbrelay.core.common;

public final class ApiPaths {
    public static final String ACTIVITY_SUMMARY = "/activity-summary";
    public static final String API_V1 = "/api/v1";
    public static final String API_V1_APPLICATIONS_APPLICATION_ID = "/api/v1/applications/{applicationId}";
    public static final String API_V1_APPLICATIONS_APPLICATION_ID_API_KEYS = API_V1_APPLICATIONS_APPLICATION_ID + "/api-keys";
    public static final String API_V1_APPLICATIONS_APPLICATION_ID_ENDPOINTS = API_V1_APPLICATIONS_APPLICATION_ID + "/endpoints";
    public static final String API_V1_APPLICATIONS_APPLICATION_ID_EVENT_TYPES = API_V1_APPLICATIONS_APPLICATION_ID + "/event-types";
    public static final String API_V1_APPLICATIONS_APPLICATION_ID_EVENTS = API_V1_APPLICATIONS_APPLICATION_ID + "/events";
    public static final String API_V1_APPLICATIONS_APPLICATION_ID_INCOMING_REQUESTS = API_V1_APPLICATIONS_APPLICATION_ID + "/incoming-requests";
    public static final String API_V1_APPLICATIONS_APPLICATION_ID_MEMBERS = API_V1_APPLICATIONS_APPLICATION_ID + "/members";
    public static final String API_V1_APPLICATIONS_APPLICATION_ID_MEMBERS_MEMBER_ID = API_V1_APPLICATIONS_APPLICATION_ID_MEMBERS + "/{memberId}";
    public static final String API_V1_AUTH = "/api/v1/auth";
    public static final String API_V1_AUTH_CSRF = API_V1_AUTH + ApiPaths.CSRF;
    public static final String API_V1_AUTH_LOGIN = API_V1_AUTH + ApiPaths.LOGIN;
    public static final String API_V1_AUTH_LOGOUT = API_V1_AUTH + ApiPaths.LOGOUT;
    public static final String API_V1_AUTH_REFRESH = API_V1_AUTH + ApiPaths.REFRESH;
    public static final String API_V1_CLIENTS = "/api/v1/clients";
    public static final String API_V1_USERS = "/api/v1/users";
    public static final String API_V1_USERS_USER_ID_APPLICATIONS = "/api/v1/users/{userId}/applications";
    public static final String CSRF = "/csrf";
    public static final String DELIVERIES = "/deliveries";
    public static final String DELIVERIES_DELIVERY_ID = "/deliveries/{deliveryId}";
    public static final String DELIVERIES_DELIVERY_ID_REPLAY = "/deliveries/{deliveryId}/replay";
    public static final String EVENTS = "/events";
    public static final String LOGIN = "/login";
    public static final String LOGIN_ATTEMPTS = "/login-attempts";
    public static final String LOGOUT = "/logout";
    public static final String ME = "/me";
    public static final String REFRESH = "/refresh";
    public static final String APPLICATION_ID = "/{applicationId}";
    public static final String CLIENT_ID = "/{clientId}";
    public static final String CLIENT_ID_AUDIT_LOGS = "/{clientId}/audit-logs";
    public static final String CLIENT_ID_USERS = "/{clientId}/users";
    public static final String CLIENT_ID_USERS_USER_ID = "/{clientId}/users/{userId}";
    public static final String CLIENT_ID_USERS_USER_ID_PASSWORD = "/{clientId}/users/{userId}/password";
    public static final String ENDPOINT_ID = "/{endpointId}";
    public static final String ENDPOINT_ID_ADMIN = "/{endpointId}/admin";
    public static final String ENDPOINT_ID_SIGNING_SECRET_ROTATE = "/{endpointId}/signing-secret/rotate";
    public static final String EVENT_ID = "/{eventId}";
    public static final String EVENT_TYPE_ID = "/{eventTypeId}";
    public static final String EVENT_TYPE_ID_ACTIVATION = "/{eventTypeId}/activation";
    public static final String KEY_ID = "/{keyId}";
    public static final String KEY_ID_ROTATE = "/{keyId}/rotate";
    public static final String USER_ID = "/{userId}";
    public static final String USER_ID_PASSWORD = "/{userId}/password";

    private ApiPaths() {}
}
