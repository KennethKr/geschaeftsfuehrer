package geschaeftsfuehrer.project;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import geschaeftsfuehrer.github.GitHubAppClient;
import geschaeftsfuehrer.github.GitHubAppClient.InstallationToken;
import geschaeftsfuehrer.github.GitHubClient;
import geschaeftsfuehrer.github.model.BoardRef;
import geschaeftsfuehrer.github.GitHubResult;
import geschaeftsfuehrer.github.RestGitHubClient;
import geschaeftsfuehrer.github.model.GitHubRepo;
import geschaeftsfuehrer.project.GitHubAppStore.App;
import geschaeftsfuehrer.run.RunRequest.Access;
import geschaeftsfuehrer.secrets.SecretStore;
import geschaeftsfuehrer.secrets.TokenSource;

/**
 * Who Geschäftsführer is on GitHub. A project acts either as the person, with their token, or as its
 * organisation's GitHub App. An app's tokens last an hour and are made from its private key
 * when needed; the key stays in the keychain.
 */
@Component
public class GitHubIdentity {

    /** A token this close to expiring is replaced, so a call never starts with one about to lapse. */
    private static final Duration MARGIN = Duration.ofMinutes(5);

    private final RestGitHubClient personal;
    private final TokenSource personalToken;
    private final GitHubAppStore apps;
    private final SecretStore secrets;
    private final GitHubAppClient appClient;
    private final Clock clock;
    private final Map<Long, InstallationToken> tokens = new ConcurrentHashMap<>();

    GitHubIdentity(RestGitHubClient personal, TokenSource personalToken, GitHubAppStore apps, SecretStore secrets,
            GitHubAppClient appClient, Clock clock) {
        this.personal = personal;
        this.personalToken = personalToken;
        this.apps = apps;
        this.secrets = secrets;
        this.appClient = appClient;
        this.clock = clock;
    }

    /** The GitHub client acting as the project has chosen. */
    public GitHubClient clientFor(Project project) {
        return project.usesApp() ? personal.as(this::appToken) : personal;
    }

    /** A client for reading something no project is asking about: the person's token if there is one, else an app's. */
    public GitHubClient anyClient() {
        return personal.as(owner -> personalToken.token().or(() -> appToken(owner)));
    }

    /** How a run of the project reaches GitHub for a repo of {@code owner}. */
    public Access accessFor(Project project, String owner) {
        Optional<App> app = project.usesApp() ? apps.forOwner(owner) : Optional.empty();
        BoardRef board = Optional.ofNullable(project.boardUrl()).flatMap(BoardRef::parse).orElse(null);
        return app.map(bot -> new Access(clientFor(project), () -> appToken(owner), bot.bot(), bot.bot(), bot.email(),
                        board))
                .orElseGet(() -> new Access(clientFor(project), project.usesApp() ? Optional::empty : personalToken,
                        project.usesApp() ? "an app that is not set up for " + owner : "you, with your personal token",
                        "Geschäftsführer", "geschaeftsfuehrer@users.noreply.github.com", board));
    }

    /** Who the project acts as, in words. */
    public String describe(Project project, List<Repo> repos) {
        if (!project.usesApp()) {
            return "you, with your personal token";
        }
        String bots = owners(repos).stream().map(owner -> apps.forOwner(owner).map(App::bot)
                .orElse("no app for " + owner)).collect(Collectors.joining(", "));
        return bots.isEmpty() ? "its organisation's app" : bots;
    }

    /** The accounts Geschäftsführer's apps comment as. */
    public Set<String> bots() {
        return apps.all().stream().map(App::bot).collect(Collectors.toSet());
    }

    /**
     * Why the project cannot act as an app yet, if it cannot: every repo's organisation needs an
     * installed app that can see the repo.
     */
    public Optional<String> problemWithApp(List<Repo> repos) {
        if (repos.isEmpty()) {
            return Optional.of("Add a repo first.");
        }
        GitHubClient asApp = personal.as(this::appToken);
        for (Repo repo : repos) {
            Optional<App> app = apps.forOwner(repo.owner());
            if (app.isEmpty()) {
                return Optional.of("There is no GitHub App for " + repo.owner() + " yet. Create one first.");
            }
            if (!app.get().installed()) {
                return Optional.of(app.get().bot() + " is not installed on " + repo.owner() + " yet.");
            }
            if (!(asApp.getRepo(repo.ref()) instanceof GitHubResult.Ok<GitHubRepo>)) {
                return Optional.of(app.get().bot() + " cannot see " + repo.fullName()
                        + ". Add the repo to the app's installation on GitHub.");
            }
        }
        return Optional.empty();
    }

    /** The token to act as the app of {@code owner}; empty when there is none installed or it cannot be made. */
    Optional<String> appToken(String owner) {
        Optional<App> app = apps.forOwner(owner).filter(App::installed);
        if (app.isEmpty()) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        InstallationToken cached = tokens.get(app.get().id());
        if (cached != null && cached.expiresAt().isAfter(now.plus(MARGIN))) {
            return Optional.of(cached.token());
        }
        return key(app.get())
                .map(pem -> appClient.token(app.get().appId(), pem, app.get().installationId(), now))
                .filter(GitHubResult.Ok.class::isInstance)
                .map(minted -> ((GitHubResult.Ok<InstallationToken>) minted).value())
                .map(token -> {
                    tokens.put(app.get().id(), token);
                    return token.token();
                });
    }

    /** Forgets the app's token, for when its installation has changed. */
    public void forget(App app) {
        tokens.remove(app.id());
    }

    /** The app's private key. It is stored encoded, since a keychain entry is one line. */
    public Optional<String> key(App app) {
        try {
            return secrets.read(app.keyName())
                    .map(encoded -> new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public boolean storeKey(App app, String pem) {
        return secrets.write(app.keyName(), Base64.getEncoder().encodeToString(pem.getBytes(StandardCharsets.UTF_8)));
    }

    private static List<String> owners(List<Repo> repos) {
        return repos.stream().map(Repo::owner).distinct().toList();
    }
}
