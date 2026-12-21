package com.mfs.wallet.config;

import com.mfs.wallet.idempotency.IdempotencyHeaderInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final IdempotencyHeaderInterceptor idempotencyHeaderInterceptor;

    public WebMvcConfig(IdempotencyHeaderInterceptor idempotencyHeaderInterceptor) {
        this.idempotencyHeaderInterceptor = idempotencyHeaderInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(idempotencyHeaderInterceptor)
                .addPathPatterns("/api/v1/**");
    }
}
