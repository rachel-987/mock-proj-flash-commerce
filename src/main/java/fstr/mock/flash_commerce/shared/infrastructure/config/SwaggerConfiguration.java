package fstr.mock.flash_commerce.shared.infrastructure.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SwaggerConfiguration {

    @Bean
    public OpenAPI flashCommerceOpenAPI() {

        return new OpenAPI()
                .info(new Info()
                        .title("FlashCommerce API")
                        .version("1.0")
                        .description(
                                "Flash Sale E-Commerce System"
                        )
                );
    }
}