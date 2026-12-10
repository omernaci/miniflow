package com.omernaci.miniflow.config;

import com.omernaci.miniflow.api.SlackApprovalController;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.i18n.CookieLocaleResolver;
import org.springframework.web.servlet.i18n.LocaleChangeInterceptor;

import java.time.Duration;
import java.util.Locale;

@Configuration
public class I18nConfig implements WebMvcConfigurer {

    private final Locale defaultLocale;

    public I18nConfig(MiniFlowProperties props) {
        this.defaultLocale = Locale.forLanguageTag(props.defaultLocale());
        LocaleContextHolder.setDefaultLocale(defaultLocale);
    }

    @Bean
    public LocaleResolver localeResolver() {
        CookieLocaleResolver resolver = new CookieLocaleResolver("miniflow-lang");
        resolver.setDefaultLocale(defaultLocale);
        resolver.setCookieMaxAge(Duration.ofDays(365));
        return resolver;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        LocaleChangeInterceptor interceptor = new LocaleChangeInterceptor();
        interceptor.setParamName("lang");
        interceptor.setIgnoreInvalidLocale(true);
        // Reading the lang form parameter would consume the raw body Slack signs.
        registry.addInterceptor(interceptor).excludePathPatterns(SlackApprovalController.CALLBACK_PATH);
    }
}
