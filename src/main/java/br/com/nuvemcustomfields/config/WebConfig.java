package br.com.nuvemcustomfields.config;

import br.com.nuvemcustomfields.i18n.AppLocaleResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {
    private final RequestTrackingInterceptor requestTracking = new RequestTrackingInterceptor();

    private final UserJourneyAuditInterceptor journeyAudit;

    private final AdminSessionInterceptor adminSessionInterceptor;
    private final BackofficeSessionInterceptor backofficeSessionInterceptor;
    private final ProductComplementsAccessInterceptor productComplementsAccessInterceptor;
    private final MerchantUiModelInterceptor merchantUiModelInterceptor;
    private final AdminCsrfInterceptor adminCsrfInterceptor;
    private final ActuatorProtectionInterceptor actuatorProtectionInterceptor;

    public WebConfig(AdminSessionInterceptor adminSessionInterceptor, BackofficeSessionInterceptor backofficeSessionInterceptor,
                     UserJourneyAuditInterceptor journeyAudit, ProductComplementsAccessInterceptor productComplementsAccessInterceptor,
                     MerchantUiModelInterceptor merchantUiModelInterceptor,
                     AdminCsrfInterceptor adminCsrfInterceptor,
                     ActuatorProtectionInterceptor actuatorProtectionInterceptor) {
        this.journeyAudit = journeyAudit;
        this.adminSessionInterceptor = adminSessionInterceptor;
        this.backofficeSessionInterceptor = backofficeSessionInterceptor;
        this.productComplementsAccessInterceptor = productComplementsAccessInterceptor;
        this.merchantUiModelInterceptor = merchantUiModelInterceptor;
        this.adminCsrfInterceptor = adminCsrfInterceptor;
        this.actuatorProtectionInterceptor = actuatorProtectionInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(requestTracking);
        registry.addInterceptor(backofficeSessionInterceptor);
        registry.addInterceptor(journeyAudit)
                .addPathPatterns("/admin/**", "/oauth/callback", "/support", "/support/", "/support/tickets/**");
        registry.addInterceptor(adminCsrfInterceptor)
                .addPathPatterns("/admin/**")
                .excludePathPatterns("/admin/embedded", "/admin/nexo/session", "/admin/nexo/open-tab");
        registry.addInterceptor(actuatorProtectionInterceptor)
                .addPathPatterns("/actuator/metrics", "/actuator/metrics/**", "/actuator/prometheus");
        registry.addInterceptor(adminSessionInterceptor)
                .addPathPatterns("/admin/**")
                .excludePathPatterns("/admin/embedded", "/admin/nexo/session", "/admin/nexo/open-tab");
        registry.addInterceptor(productComplementsAccessInterceptor)
                .addPathPatterns("/admin/apps", "/admin/apps/", "/admin/apps/complements", "/admin/apps/complements/**");
        registry.addInterceptor(new MerchantUiLayoutInterceptor()).addPathPatterns("/admin/**");
        registry.addInterceptor(merchantUiModelInterceptor)
                .addPathPatterns("/admin/**", "/support/", "/support/tickets/{ticketId}")
                .excludePathPatterns("/admin/embedded", "/admin/nexo/session", "/admin/nexo/open-tab");
    }

    @Override
    public void extendHandlerExceptionResolvers(java.util.List<org.springframework.web.servlet.HandlerExceptionResolver> resolvers) {
        resolvers.add(0, requestTracking);
    }

    /** O nome do bean precisa ser localeResolver: e por ele que o DispatcherServlet procura. */
    @Bean
    public LocaleResolver localeResolver() {
        return new AppLocaleResolver();
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/public/stores/*/buyer-uploads/**")
                .allowedOriginPatterns("*").allowedMethods("GET","POST","DELETE","OPTIONS")
                .allowedHeaders("Content-Type","X-Upload-Session","X-Upload-Request").maxAge(1800);
        registry.addMapping("/public/**")
                .allowedOriginPatterns("*")
                .allowedMethods("GET", "HEAD", "OPTIONS")
                .allowedHeaders("*")
                .maxAge(1800);
    }
}
