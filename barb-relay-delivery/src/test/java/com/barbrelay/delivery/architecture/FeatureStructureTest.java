package com.barbrelay.delivery.architecture;

import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Repository;
import static org.junit.jupiter.api.Assertions.*;

class FeatureStructureTest {
    @Test
    void controllersUseServicesRatherThanJdbcPersistence() throws Exception {
        var resolver = new PathMatchingResourcePatternResolver();
        var metadata = new CachingMetadataReaderFactory(resolver);
        for (var resource :
                resolver.getResources("classpath*:com/barbrelay/delivery/**/*.class")) {
            String name = metadata.getMetadataReader(resource).getClassMetadata().getClassName();
            if (name.contains("$") || name.endsWith("Test")) continue;
            Class<?> type = Class.forName(name, false, getClass().getClassLoader());
            if (!AnnotatedElementUtils.hasAnnotation(type, Controller.class)) continue;
            for (var constructor : type.getDeclaredConstructors()) {
                for (Class<?> dependency : constructor.getParameterTypes())
                    assertNotPersistence(dependency);
            }
            for (var field : type.getDeclaredFields()) assertNotPersistence(field.getType());
        }
    }

    private void assertNotPersistence(Class<?> type) {
        assertFalse(AnnotatedElementUtils.hasAnnotation(type, Repository.class), type.getName());
        assertFalse(JdbcOperations.class.isAssignableFrom(type), type.getName());
    }
}
