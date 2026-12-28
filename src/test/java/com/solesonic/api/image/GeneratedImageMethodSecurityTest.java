package com.solesonic.api.image;

import com.solesonic.model.image.GeneratedImage;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.image.GeneratedImageService;
import com.solesonic.service.image.ImageGenerationService;
import com.solesonic.service.image.ImageToolCatalog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * That reading any user's image is enforced for {@code image-admin}, not merely annotated.
 */
class GeneratedImageMethodSecurityTest {

    private static final UUID IMAGE_ID = UUID.randomUUID();

    private static GeneratedImageService generatedImageService;

    @Configuration
    @EnableMethodSecurity
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    static class MethodSecurityConfiguration {

        @Bean
        GeneratedImageController generatedImageController() {
            return new GeneratedImageController(mock(ImageGenerationService.class), generatedImageService,
                    new ImageToolCatalog(16), new UserRequestContext());
        }
    }

    @BeforeEach
    void beforeEach() {
        generatedImageService = mock(GeneratedImageService.class);
    }

    @AfterEach
    void afterEach() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void refusesACallerWithoutTheRole() {
        authenticated("ROLE_rag-admin");

        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(MethodSecurityConfiguration.class)) {
            GeneratedImageController controller = context.getBean(GeneratedImageController.class);

            assertThatThrownBy(() -> controller.downloadAny(IMAGE_ID)).isInstanceOf(AccessDeniedException.class);
            verifyNoInteractions(generatedImageService);
        }
    }

    @Test
    void letsAnImageAdminThrough() {
        GeneratedImage generatedImage = new GeneratedImage();
        generatedImage.setContentType("image/png");
        generatedImage.setSha256("digest");
        generatedImage.setImageData(new byte[]{1});
        when(generatedImageService.getAny(IMAGE_ID)).thenReturn(generatedImage);

        authenticated("ROLE_image-admin");

        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(MethodSecurityConfiguration.class)) {
            assertThat(context.getBean(GeneratedImageController.class).downloadAny(IMAGE_ID).getBody())
                    .containsExactly(1);
        }
    }

    private static void authenticated(String authority) {
        SecurityContextHolder.getContext()
                .setAuthentication(new TestingAuthenticationToken("caller", null, authority));
    }
}
