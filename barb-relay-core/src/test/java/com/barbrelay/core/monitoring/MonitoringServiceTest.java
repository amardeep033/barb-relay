package com.barbrelay.core.monitoring;

import org.springframework.http.HttpStatus;
import com.barbrelay.core.monitoring.dto.DeliverySummary;
import com.barbrelay.core.monitoring.dto.ReplayReceipt;

import com.barbrelay.core.apikey.ApiKeyService;
import com.barbrelay.core.apikey.ApiKeyPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import com.barbrelay.core.common.security.ApplicationAuthorization;
import com.barbrelay.core.auth.access.ResourceAccess;
import com.barbrelay.contracts.messaging.DeliveryCommand;
import com.barbrelay.core.delivery.outbox.Outbox;
import com.barbrelay.core.endpoint.Endpoint;
import com.barbrelay.core.endpoint.EndpointDeliveryReader;
import com.barbrelay.core.endpoint.EndpointRepository;
import com.barbrelay.core.delivery.persistence.DeliveryProjectionStore;
import com.barbrelay.core.eventtype.EventType;
import com.barbrelay.core.eventtype.EventTypeRepository;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MonitoringServiceTest {
    @Mock ApiKeyService keys; @Mock ResourceAccess access; @Mock MonitoringStore store;
    @Mock DeliveryProjectionStore deliveries; @Mock EndpointRepository endpoints; @Mock EventTypeRepository types; @Mock Outbox outbox;
    UUID app=UUID.randomUUID(),source=UUID.randomUUID(),event=UUID.randomUUID(),endpointId=UUID.randomUUID(),typeId=UUID.randomUUID();
    MonitoringService service;
    @BeforeEach void setup(){ principal(app); service=new MonitoringService(new ApplicationAuthorization(keys, access),access,store,deliveries,new EndpointDeliveryReader(endpoints),types,outbox); }
    @Test void replayRetryReturnsTheOriginalReceiptWithoutPublishingAgain(){

        var receipt=new ReplayReceipt(UUID.randomUUID(),event,source,Instant.now());
        when(store.replay(app,"request",source)).thenReturn(Optional.of(receipt));
        assertEquals(receipt,service.replay(app,source,"key","request"));
        verifyNoInteractions(deliveries,endpoints,types,outbox);
    }
    @Test void successfulOrPendingDeliveryCannotBeReplayed(){

        when(store.delivery(app,source)).thenReturn(Optional.of(delivery(false,"Only permanently failed deliveries can be replayed")));
        var error=assertThrows(ResponseStatusException.class,()->service.replay(app,source,"key","request"));
        assertEquals(409,error.getStatusCode().value()); verifyNoInteractions(outbox,deliveries);
    }
    @Test void replayUsesNewDeliveryIdentityAndCurrentEndpointSnapshot(){

        when(store.delivery(app,source)).thenReturn(Optional.of(delivery(true,null)));
        var endpoint=new Endpoint(app,"https://example.com/hook",null,Set.of());
        ReflectionTestUtils.setField(endpoint,"id",endpointId); endpoint.rotateSigningSecret("current-encrypted");endpoint.configure(true,25,3,12000,4);
        when(endpoints.findByIdAndApplicationId(endpointId,app)).thenReturn(Optional.of(endpoint));
        when(store.eventTypeId(event)).thenReturn(typeId);
        when(types.findByIdAndApplicationId(typeId,app)).thenReturn(Optional.of(new EventType(app,"order.created",null)));
        when(store.rawBody(source)).thenReturn("{\"original\":true}");
        var receipt=service.replay(app,source,"key","request");
        assertNotEquals(source,receipt.id());assertEquals(source,receipt.replayOfId());assertEquals(event,receipt.eventId());
        var command=ArgumentCaptor.forClass(DeliveryCommand.class);
        verify(outbox).enqueue(any(),eq(receipt.id()),eq("barb-relay.delivery"),eq("delivery.requested"),command.capture());
        assertEquals(source,command.getValue().replayOfId());assertEquals(1,command.getValue().attemptNumber());
        assertEquals("current-encrypted",command.getValue().signingSecretEncrypted());assertEquals(12000,command.getValue().timeoutMs());
        assertEquals("{\"original\":true}",command.getValue().body());
        verify(deliveries).delivery(receipt.id(),event,app,endpointId,endpoint.getUrl(),source,endpoint.getMaxAttempts());
        verify(store).replayRequest(eq(app),eq("request"),eq(receipt.id()),any());
    }
    @Test void invalidPaginationIsRejectedBeforeDatabaseAccess(){

        assertEquals(400,assertThrows(ResponseStatusException.class,()->service.events(app,"key","","",-1,20)).getStatusCode().value());
        assertEquals(400,assertThrows(ResponseStatusException.class,()->service.events(app,"key","","",0,101)).getStatusCode().value());
        verifyNoInteractions(store);
    }
    @Test void replayRequiresAnIdempotencyKey(){

        assertEquals(400,assertThrows(ResponseStatusException.class,()->service.replay(app,source,"key",null)).getStatusCode().value());
        verifyNoInteractions(store,outbox);
    }
    @Test void replayRejectsKeyRevokedBeforeLockWasAcquired(){
        doThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED)).when(keys).requireActive(any());
        assertEquals(401,assertThrows(ResponseStatusException.class,()->service.replay(app,source,"key","request")).getStatusCode().value());
        var order=inOrder(access,keys);
        order.verify(access).lockedApplication(app);
        order.verify(keys).requireActive(any());
        verifyNoInteractions(store,outbox);
    }
    @AfterEach void clearPrincipal() { SecurityContextHolder.clearContext(); }
    private void principal(UUID appId) {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new ApiKeyPrincipal(UUID.randomUUID(), appId), null, List.of()));
    }
    private DeliverySummary delivery(boolean replay,String reason){
        return new DeliverySummary(source,event,endpointId,"order.created","https://example.com/hook","DEAD",2,503,"HTTP 503",Instant.now(),Instant.now(),null,null,replay,reason);
    }
}
