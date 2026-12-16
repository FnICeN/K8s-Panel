package com.ficn.panel.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;
import org.springframework.web.method.HandlerTypePredicate;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 便携（Windows 解压即用）模式：由 Spring Boot 一个进程同时承担 nginx 的工作。
 * <ul>
 *   <li>托管前端静态文件（打包目录下的 web/），并对 Vue Router history 路由回退到 index.html；</li>
 *   <li>context-path 在该模式下为根路径，Controller 统一加上 /api 前缀，对外 URL 与开发/Docker 环境一致；</li>
 *   <li>/grafana-proxy/ 反向代理，代替 nginx / Vite 中的同名配置。</li>
 * </ul>
 */
@Configuration
@Profile("portable")
public class PortableWebConfig implements WebMvcConfigurer {

    @Value("${panel.web-dir:web}")
    private String webDir;

    @Override
    public void configurePathMatch(PathMatchConfigurer configurer) {
        configurer.addPathPrefix("/api", HandlerTypePredicate.forBasePackage("com.ficn.panel.controller"));
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        // 资源处理器不接受空路径，根路径 / 需要显式转发到 index.html
        registry.addViewController("/").setViewName("forward:/index.html");
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String location = Path.of(webDir).toAbsolutePath().normalize().toUri().toString();
        registry.addResourceHandler("/**")
                .addResourceLocations(location)
                .setCacheControl(CacheControl.noCache())
                .resourceChain(false)
                .addResolver(new SpaFallbackResolver());
    }

    @Bean
    public ServletRegistrationBean<GrafanaProxyServlet> grafanaProxyServlet(
            @Value("${grafana.scheme:http}") String scheme,
            @Value("${grafana.host:127.0.0.1}") String host,
            @Value("${grafana.port:3000}") int port) {
        ServletRegistrationBean<GrafanaProxyServlet> bean = new ServletRegistrationBean<>(
                new GrafanaProxyServlet(scheme, host, port), GrafanaProxyServlet.PREFIX + "/*");
        bean.setName("grafanaProxy");
        return bean;
    }

    /** 找不到文件且不像静态资源（无扩展名、非 /api）时，返回 index.html，交给前端路由处理。 */
    private static class SpaFallbackResolver extends PathResourceResolver {
        @Override
        protected Resource getResource(String resourcePath, Resource location) throws IOException {
            Resource requested = location.createRelative(resourcePath);
            if (requested.exists() && requested.isReadable()) {
                return requested;
            }
            String lastSegment = resourcePath.substring(resourcePath.lastIndexOf('/') + 1);
            if (resourcePath.startsWith("api/") || lastSegment.contains(".")) {
                return null;
            }
            return location.createRelative("index.html");
        }
    }
}
