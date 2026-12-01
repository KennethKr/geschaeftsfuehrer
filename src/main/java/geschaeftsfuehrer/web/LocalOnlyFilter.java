package geschaeftsfuehrer.web;

import java.io.IOException;
import java.util.Set;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Binding to loopback keeps the network out, but not the browser: any web page can
 * send requests to a local port. Refusing foreign Host headers stops DNS rebinding,
 * and refusing foreign Origins on state-changing requests stops cross-site posts.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LocalOnlyFilter extends OncePerRequestFilter {

    private static final Set<String> READ_ONLY = Set.of("GET", "HEAD", "OPTIONS");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (allowed(request)) {
            chain.doFilter(request, response);
        } else {
            response.setStatus(HttpStatus.FORBIDDEN.value());
        }
    }

    private static boolean allowed(HttpServletRequest request) {
        Set<String> hosts = Set.of("127.0.0.1:" + request.getLocalPort(), "localhost:" + request.getLocalPort());
        String host = request.getHeader("Host");
        if (host == null || !hosts.contains(host.toLowerCase())) {
            return false;
        }
        String origin = request.getHeader("Origin");
        return READ_ONLY.contains(request.getMethod())
                || origin == null
                || hosts.stream().anyMatch(own -> origin.equalsIgnoreCase("http://" + own));
    }
}
