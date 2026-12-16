package com.ficn.panel.config;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Grafana 反向代理，等价于 vite.grafana-proxy.ts / nginx 的 /grafana-proxy/ 配置。
 * <p>
 * Grafana 默认带 X-Frame-Options: deny，且自身 root_url 指向 localhost:3000，无法直接放进 iframe，
 * 因此由面板后端代理：去掉禁止嵌入的响应头、改写重定向 / Cookie / HTML 中的地址。
 * 仅在 portable 配置下注册（见 {@link PortableWebConfig}）。
 */
public class GrafanaProxyServlet extends HttpServlet {

    public static final String PREFIX = "/grafana-proxy";

    /** 逐跳头，不能转发；host 与 content-length 由 HttpClient 自行生成。 */
    private static final Set<String> SKIP_REQUEST_HEADERS = Set.of(
            "host", "connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "te",
            "trailer", "transfer-encoding", "upgrade", "content-length", "expect",
            // 与 Vite 代理一致：去掉 Origin，否则 Grafana 的同源校验会拒绝 POST /api/ds/query
            "origin",
            // 压缩响应无法改写 HTML，要求 Grafana 返回未压缩内容
            "accept-encoding");

    private static final Set<String> SKIP_RESPONSE_HEADERS = Set.of(
            "connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "te", "trailer",
            "transfer-encoding", "upgrade", "content-length",
            "x-frame-options", "content-security-policy", "content-security-policy-report-only");

    private static final Pattern COOKIE_DOMAIN = Pattern.compile(";\\s*Domain=[^;]*", Pattern.CASE_INSENSITIVE);
    private static final Pattern COOKIE_SECURE = Pattern.compile(";\\s*Secure", Pattern.CASE_INSENSITIVE);
    private static final Pattern COOKIE_PATH = Pattern.compile(";\\s*Path=/[^;]*", Pattern.CASE_INSENSITIVE);

    private final String targetScheme;
    private final String targetHost;
    private final int targetPort;
    private final HttpClient client;

    public GrafanaProxyServlet(String targetScheme, String targetHost, int targetPort) {
        this.targetScheme = targetScheme;
        this.targetHost = targetHost;
        this.targetPort = targetPort;
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = req.getRequestURI().substring(PREFIX.length());
        if (path.isEmpty()) {
            path = "/";
        }
        String query = req.getQueryString();
        URI target = URI.create(targetScheme + "://" + targetHost + ":" + targetPort
                + escapeIllegal(path) + (query == null ? "" : "?" + escapeIllegal(query)));

        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(target);
            copyRequestHeaders(req, builder);
            long contentLength = req.getContentLengthLong();
            HttpRequest.BodyPublisher bodyPublisher;
            if (contentLength > 0) {
                bodyPublisher = HttpRequest.BodyPublishers.fromPublisher(
                        HttpRequest.BodyPublishers.ofInputStream(() -> inputStream(req)), contentLength);
            } else if (req.getHeader("Transfer-Encoding") != null) {
                bodyPublisher = HttpRequest.BodyPublishers.ofInputStream(() -> inputStream(req));
            } else {
                bodyPublisher = HttpRequest.BodyPublishers.noBody();
            }
            builder.method(req.getMethod(), bodyPublisher);

            HttpResponse<InputStream> upstream = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = upstream.body()) {
                writeResponse(req, resp, upstream, body);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            badGateway(resp, e);
        } catch (IOException | RuntimeException e) {
            badGateway(resp, e);
        }
    }

    private void copyRequestHeaders(HttpServletRequest req, HttpRequest.Builder builder) {
        Enumeration<String> names = req.getHeaderNames();
        while (names.hasMoreElements()) {
            String name = names.nextElement();
            String lower = name.toLowerCase(Locale.ROOT);
            if (SKIP_REQUEST_HEADERS.contains(lower)) {
                continue;
            }
            Enumeration<String> values = req.getHeaders(name);
            while (values.hasMoreElements()) {
                String value = values.nextElement();
                if ("cookie".equals(lower)) {
                    value = stripPanelSessionCookie(value);
                    if (value.isEmpty()) {
                        continue;
                    }
                }
                builder.header(name, value);
            }
        }
        builder.header("Accept-Encoding", "identity");
    }

    /** 面板自己的会话 Cookie 没必要发给 Grafana。 */
    private static String stripPanelSessionCookie(String cookieHeader) {
        StringBuilder sb = new StringBuilder();
        for (String part : cookieHeader.split(";\\s*")) {
            if (part.isEmpty() || part.startsWith("JSESSIONID=") || part.startsWith("SESSION=")) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append("; ");
            }
            sb.append(part);
        }
        return sb.toString();
    }

    private void writeResponse(HttpServletRequest req, HttpServletResponse resp,
                               HttpResponse<InputStream> upstream, InputStream body) throws IOException {
        resp.setStatus(upstream.statusCode());
        upstream.headers().map().forEach((name, values) -> {
            String lower = name.toLowerCase(Locale.ROOT);
            if (SKIP_RESPONSE_HEADERS.contains(lower) || name.startsWith(":")) {
                return;
            }
            for (String value : values) {
                switch (lower) {
                    case "location" -> resp.addHeader(name, rewriteLocation(value));
                    case "set-cookie" -> resp.addHeader(name, rewriteCookie(value));
                    default -> resp.addHeader(name, value);
                }
            }
        });

        String contentType = upstream.headers().firstValue("content-type").orElse("");
        if (contentType.toLowerCase(Locale.ROOT).contains("text/html")) {
            String html = new String(body.readAllBytes(), StandardCharsets.UTF_8);
            byte[] rewritten = rewriteHtml(html, req.getScheme() + "://" + req.getHeader("Host") + PREFIX)
                    .getBytes(StandardCharsets.UTF_8);
            resp.setContentLength(rewritten.length);
            resp.getOutputStream().write(rewritten);
            return;
        }

        boolean stream = contentType.toLowerCase(Locale.ROOT).contains("text/event-stream");
        OutputStream out = resp.getOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = body.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            if (stream) {
                out.flush();
            }
        }
    }

    private String rewriteLocation(String location) {
        if (location.startsWith(PREFIX)) {
            return location;
        }
        if (location.startsWith("/")) {
            return PREFIX + location;
        }
        return location
                .replace(originOfTarget(), PREFIX)
                .replace("http://localhost:3000", PREFIX);
    }

    private static String rewriteCookie(String cookie) {
        String result = COOKIE_DOMAIN.matcher(cookie).replaceAll("");
        result = COOKIE_SECURE.matcher(result).replaceAll("");
        return COOKIE_PATH.matcher(result).replaceFirst("; Path=" + PREFIX);
    }

    private String rewriteHtml(String html, String publicOrigin) {
        return html
                .replace("<base href=\"/\" />", "<base href=\"" + PREFIX + "/\" />")
                .replace("<base href=\"/\">", "<base href=\"" + PREFIX + "/\">")
                .replace("http://localhost:3000", publicOrigin)
                .replace(originOfTarget(), publicOrigin)
                .replace("\"appSubUrl\":\"\"", "\"appSubUrl\":\"" + PREFIX + "\"");
    }

    private String originOfTarget() {
        return targetScheme + "://" + targetHost + ":" + targetPort;
    }

    /** 浏览器可能原样发出 { } | 等字符，URI.create 不接受，这里补上百分号编码。 */
    private static String escapeIllegal(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (byte b : raw.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xff);
            if (c > 0x20 && c < 0x7f && "\"<>\\^`{|}".indexOf(c) < 0) {
                sb.append(c);
            } else {
                sb.append('%').append(String.format("%02X", b & 0xff));
            }
        }
        return sb.toString();
    }

    private static InputStream inputStream(HttpServletRequest req) {
        try {
            return req.getInputStream();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private void badGateway(HttpServletResponse resp, Exception e) throws IOException {
        if (resp.isCommitted()) {
            return;
        }
        resp.reset();
        resp.setStatus(HttpServletResponse.SC_BAD_GATEWAY);
        resp.setContentType("text/plain; charset=utf-8");
        resp.getWriter().write("云网监控仪表盘代理失败：无法连接 Grafana（" + targetHost + ":" + targetPort + "）\n"
                + e.getMessage());
    }
}
