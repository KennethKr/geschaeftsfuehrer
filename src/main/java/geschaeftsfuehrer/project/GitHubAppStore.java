package geschaeftsfuehrer.project;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class GitHubAppStore {

    /**
     * A GitHub App belonging to an organisation.
     *
     * @param botId          the user id of its bot account, or null when it could not be looked up
     * @param installationId where it is installed on its organisation, or null when it is not yet
     */
    public record App(long id, String owner, long appId, String slug, String htmlUrl, Long botId, Long installationId) {

        public boolean installed() {
            return installationId != null;
        }

        /** The name its comments and commits appear under. */
        public String bot() {
            return slug + "[bot]";
        }

        /** The address that makes its commits link to the bot account. */
        String email() {
            return (botId == null ? "" : botId + "+") + bot() + "@users.noreply.github.com";
        }

        public String installUrl() {
            return htmlUrl + "/installations/new";
        }

        /** The keychain entry its private key is kept under. */
        String keyName() {
            return "geschaeftsfuehrer-app-" + appId;
        }
    }

    private static final String SELECT =
            "select id, owner, app_id, slug, html_url, bot_id, installation_id from github_app";

    private final JdbcClient jdbc;

    GitHubAppStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<App> forOwner(String owner) {
        return jdbc.sql(SELECT + " where owner = ?").param(owner).query(App.class).optional();
    }

    public List<App> all() {
        return jdbc.sql(SELECT + " order by owner").query(App.class).list();
    }

    /** Records the organisation's app; an earlier one for the same organisation is replaced. */
    public void save(String owner, long appId, String slug, String htmlUrl, Long botId) {
        jdbc.sql("insert into github_app (owner, app_id, slug, html_url, bot_id) values (?, ?, ?, ?, ?)"
                        + " on conflict (owner) do update set app_id = excluded.app_id, slug = excluded.slug,"
                        + " html_url = excluded.html_url, bot_id = excluded.bot_id, installation_id = null")
                .params(owner, appId, slug, htmlUrl, botId).update();
    }

    /** Sets where the app is installed; null when it no longer is. */
    public void installed(long id, Long installationId) {
        jdbc.sql("update github_app set installation_id = ? where id = ?").params(installationId, id).update();
    }
}
