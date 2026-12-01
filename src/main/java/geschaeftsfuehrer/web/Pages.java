package geschaeftsfuehrer.web;

import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletResponse;

/** What every controller does the same way. */
public final class Pages {

    private Pages() {}

    /** The thing the URL names, or a 404. */
    static <T> T existing(Optional<T> found) {
        return found.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /** Marks the answer as a form sent back for correction. htmx is configured to still show it. */
    static void rejected(HttpServletResponse response) {
        response.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
    }
}
