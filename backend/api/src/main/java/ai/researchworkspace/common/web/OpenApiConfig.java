package ai.researchworkspace.common.web;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Header of the public API description (Ch.20.1): session cookie plus CSRF header, served from the same origin as
 * the web app, so the server URL is relative and the document does not depend on the host that generated it.
 */
@Configuration(proxyBeanMethods = false)
class OpenApiConfig {
    @Bean
    OpenAPI publicApi() {
        return new OpenAPI()
                .info(new Info().title("Research Workspace public API").version("v1")
                        .description("Blueprint Ch.20. Errors are RFC 9457 problem details with a stable code."))
                .servers(List.of(new Server().url("/")))
                .components(new Components()
                        .addSecuritySchemes("session", new SecurityScheme().type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.COOKIE).name("rw_session"))
                        .addSecuritySchemes("csrf", new SecurityScheme().type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER).name("X-CSRF-Token")))
                .addSecurityItem(new SecurityRequirement().addList("session").addList("csrf"));
    }

    /** Readable, stable operation ids: {@code ProjectController.update} becomes {@code project_update}. */
    @Bean
    OperationCustomizer operationIds() {
        return (operation, handler) -> {
            String type = handler.getBeanType().getSimpleName().replace("Controller", "");
            String prefix = Character.toLowerCase(type.charAt(0)) + type.substring(1);
            return operation.operationId(prefix + "_" + handler.getMethod().getName());
        };
    }
}
