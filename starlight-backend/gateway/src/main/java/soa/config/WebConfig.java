package soa.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import soa.filter.JwtAuthFilter;
import soa.filter.RateLimiterInterceptor;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Autowired
    JwtAuthFilter jwtAuthFilter;

    @Autowired(required = false)
    RateLimiterInterceptor rateLimiterInterceptor;

    @Value("${cors.allowed-origins:http://localhost:*,http://127.0.0.1:*,https://*.vercel.app}")
    private String allowedOriginPatterns;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        if (rateLimiterInterceptor != null) {
            registry.addInterceptor(rateLimiterInterceptor)
                    .order(1)
                    .addPathPatterns("/api/**")
                    .excludePathPatterns("/actuator/**", "/swagger-ui/**", "/v3/api-docs/**", "/api-docs/**");
        }
        registry.addInterceptor(jwtAuthFilter)
                .order(2)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/auth/**",
                        "/api/rooms/**",
                        "/api/reviews/room/**",
                        "/api/bookings/promos",
                        "/api/ml/health",
                        "/api/ml/predict/pricing"
                );
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        String[] patterns = allowedOriginPatterns.split("\\s*,\\s*");
        registry.addMapping("/**")
                .allowedOriginPatterns(patterns)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders("X-RateLimit-Limit", "X-RateLimit-Remaining", "Retry-After", "X-Correlation-ID", "Idempotency-Key")
                .allowCredentials(true);
    }
}
