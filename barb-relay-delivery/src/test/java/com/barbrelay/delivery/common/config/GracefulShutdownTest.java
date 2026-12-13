package com.barbrelay.delivery.common.config;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import static org.junit.jupiter.api.Assertions.*;

class GracefulShutdownTest {
    private static class Listener extends SimpleMessageListenerContainer {
        long timeout() { return getShutdownTimeout(); }
        boolean forceStop() { return isForceStop(); }
    }
    @Test void listenersDrainCurrentWorkBeforeClosingTheirChannels() {
        var listener = new Listener();
        new RabbitMqConfig().listenerShutdown(70000).configure(listener);
        assertEquals(70000, listener.timeout());
        assertFalse(listener.forceStop());
        assertThrows(IllegalArgumentException.class, () -> new RabbitMqConfig().listenerShutdown(5000));
    }
}
