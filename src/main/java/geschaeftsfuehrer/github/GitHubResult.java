package geschaeftsfuehrer.github;

import java.util.function.Function;

import geschaeftsfuehrer.secrets.Keychain;

/** Every way a GitHub call can end: with the answer, or with the reason there is none. */
public sealed interface GitHubResult<T> {

    record Ok<T>(T value) implements GitHubResult<T> {}

    record Failed<T>(Failure failure) implements GitHubResult<T> {}

    enum Failure {
        /** No token is configured, so GitHub was not called. */
        NO_TOKEN("No GitHub token. Store one with: " + Keychain.STORE_GITHUB_TOKEN),
        /** The token is wrong, expired, or not allowed to do this. */
        UNAUTHORISED("GitHub rejected the token, or the token is not allowed to do this."),
        /** It does not exist or the token cannot see it; GitHub does not say which. */
        NOT_FOUND("GitHub says not found, or the token has no access to it."),
        RATE_LIMITED("GitHub rate limit reached. Try again later."),
        /** GitHub understood the request and refused it, for example a pull request with nothing to merge. */
        REFUSED("GitHub refused the request."),
        /** No usable answer: network failure, server error, or a body that is not GitHub's. */
        UNREACHABLE("Could not reach GitHub.");

        private final String message;

        Failure(String message) {
            this.message = message;
        }

        /** The failure in words a person can act on. */
        public String message() {
            return message;
        }
    }

    static <T> GitHubResult<T> failed(Failure failure) {
        return new Failed<>(failure);
    }

    /** The answer turned into something else, or the same failure. */
    default <R> GitHubResult<R> map(Function<T, R> change) {
        return switch (this) {
            case Ok<T> ok -> new Ok<>(change.apply(ok.value()));
            case Failed<T> failed -> new Failed<>(failed.failure());
        };
    }
}
