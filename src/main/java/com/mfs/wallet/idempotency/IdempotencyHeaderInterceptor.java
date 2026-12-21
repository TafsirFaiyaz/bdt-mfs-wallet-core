package com.mfs.wallet.idempotency;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Validates the {@code Idempotency-Key} HTTP header early on every controller handler
 * annotated with {@link Idempotent}, rejecting missing or malformed keys with
 * {@code 400 Bad Request}.
 */
@Component
public class IdempotencyHeaderInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod handlerMethod
                && handlerMethod.hasMethodAnnotation(Idempotent.class)) {
            String rawKey = request.getHeader(IdempotencyHeaders.IDEMPOTENCY_KEY);
            IdempotencyHeaders.validateAndNormalize(rawKey);
        }
        return true;
    }
}
