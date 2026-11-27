package pe.gob.mtc.wallet.diagnostics.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import pe.gob.mtc.wallet.diagnostics.application.port.DiagnosticsRepository;
import pe.gob.mtc.wallet.diagnostics.config.DiagnosticsProperties;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;

class IngestionServiceWiringV0720Test {
    @Test
    void springSelectsProductionConstructor() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(DiagnosticsRepository.class, () -> mock(DiagnosticsRepository.class));
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.registerBean(Validator.class, () -> mock(Validator.class));
            context.registerBean(DiagnosticsProperties.class, () -> mock(DiagnosticsProperties.class));
            context.register(IngestionService.class);
            context.refresh();
            assertNotNull(context.getBean(IngestionService.class));
        }
    }
}
