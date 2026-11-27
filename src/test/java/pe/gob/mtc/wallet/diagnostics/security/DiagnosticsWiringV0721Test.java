package pe.gob.mtc.wallet.diagnostics.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.context.annotation.Configuration;
import org.springframework.aop.support.AopUtils;
import pe.gob.mtc.wallet.diagnostics.api.*;
import pe.gob.mtc.wallet.diagnostics.application.*;
import pe.gob.mtc.wallet.diagnostics.config.DiagnosticsProperties;
import pe.gob.mtc.wallet.diagnostics.infrastructure.*;
import pe.gob.mtc.wallet.diagnostics.domain.DiagnosticsException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DiagnosticsWiringV0721Test {
    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class Transactions {}

    @Test
    void applicationBeansWireTogetherWithoutExternalServices() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class));
            context.registerBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class));
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.registerBean(Validator.class, () -> mock(Validator.class));
            context.registerBean(DiagnosticsProperties.class,
                    () -> new DiagnosticsProperties(65536, 50, 300, 8));
            // The real key loader has separate crypto tests. No institutional keys here.
            context.registerBean(EncryptionKeyRing.class, () -> mock(EncryptionKeyRing.class));
            context.register(Transactions.class, PostgresDiagnosticsRepository.class,
                    ProviderDeviceSyncRepository.class, AdminService.class, IngestionService.class,
                    DeviceRequestAuthenticator.class, ProviderServiceIdentity.class,
                    JweEnvelopeService.class, DiagnosticsController.class, AdminController.class,
                    ProviderSyncController.class, EncryptionKeyController.class, GlobalExceptionHandler.class);
            context.refresh();
            for (Class<?> type : new Class<?>[] {DiagnosticsController.class, AdminController.class,
                    ProviderSyncController.class, EncryptionKeyController.class, GlobalExceptionHandler.class,
                    JweEnvelopeService.class, ProviderServiceIdentity.class}) {
                assertNotNull(context.getBean(type));
            }
            assertTrue(AopUtils.isAopProxy(context.getBean(IngestionService.class)));
            assertTrue(AopUtils.isAopProxy(context.getBean(AdminService.class)));
            assertTrue(AopUtils.isAopProxy(context.getBean(ProviderDeviceSyncRepository.class)));
            var authenticator = context.getBean(DeviceRequestAuthenticator.class);
            assertThrows(DiagnosticsException.class,
                    () -> authenticator.authenticate(null, null, null, null, null, new byte[0]));
            // Spring invokes InitializingBean.afterPropertiesSet during refresh.
            // Allow only that lifecycle call; all database interactions remain forbidden.
            var jdbc = context.getBean(JdbcTemplate.class);
            verify(jdbc, times(1)).afterPropertiesSet();
            verifyNoMoreInteractions(jdbc);
        }
    }
}
