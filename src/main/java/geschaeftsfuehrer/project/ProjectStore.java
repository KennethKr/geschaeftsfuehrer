package geschaeftsfuehrer.project;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import geschaeftsfuehrer.github.model.GitHubRepo;

@Repository
public class ProjectStore {

    private static final String REPO_COLUMNS = "repo.id, repo.github_id, repo.owner, repo.name, repo.private, repo.image";

    private final JdbcClient jdbc;

    ProjectStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Project> projects() {
        return jdbc.sql("select id, name, board_url, identity from project order by name collate nocase").query(Project.class).list();
    }

    public Optional<Project> project(long id) {
        return jdbc.sql("select id, name, board_url, identity from project where id = ?").param(id).query(Project.class).optional();
    }

    /** The project with this name, created if there is none yet. */
    public Project projectNamed(String name) {
        jdbc.sql("insert into project (name) values (?) on conflict do nothing").param(name).update();
        return jdbc.sql("select id, name, board_url, identity from project where name = ?").param(name).query(Project.class).single();
    }

    /** False when another project already has the name. */
    public boolean renameProject(long id, String name) {
        return jdbc.sql("update or ignore project set name = ? where id = ?").params(name, id).update() == 1;
    }

    /** Sets who the project acts as on GitHub. */
    public void identity(long projectId, String identity) {
        jdbc.sql("update project set identity = ? where id = ?").params(identity, projectId).update();
    }

    /** Sets the project's board; null disconnects it. */
    public void board(long projectId, String boardUrl) {
        jdbc.sql("update project set board_url = ? where id = ?").params(boardUrl, projectId).update();
    }

    public List<Repo> reposOf(long projectId) {
        return jdbc.sql("select " + REPO_COLUMNS + " from repo"
                        + " join project_repo on project_repo.repo_id = repo.id"
                        + " where project_repo.project_id = ?"
                        + " order by repo.owner collate nocase, repo.name collate nocase")
                .param(projectId)
                .query(ProjectStore::repo)
                .list();
    }

    public Optional<Repo> repo(long id) {
        return jdbc.sql("select " + REPO_COLUMNS + " from repo where id = ?").param(id).query(ProjectStore::repo).optional();
    }

    /**
     * Records the repo as GitHub describes it now and links it to the project.
     * Safe to repeat: both steps converge on the same state.
     */
    public void linkRepo(long projectId, GitHubRepo repo) {
        jdbc.sql("insert into repo (github_id, owner, name, private) values (?, ?, ?, ?)"
                        + " on conflict (github_id) do update"
                        + " set owner = excluded.owner, name = excluded.name, private = excluded.private")
                .params(repo.id(), repo.owner(), repo.name(), repo.isPrivate() ? 1 : 0)
                .update();
        jdbc.sql("insert into project_repo (project_id, repo_id)"
                        + " select ?, id from repo where github_id = ?"
                        + " on conflict do nothing")
                .params(projectId, repo.id())
                .update();
    }

    /** Removes only the link; the repo row stays, because other projects and its history may need it. */
    public void unlinkRepo(long projectId, long repoId) {
        jdbc.sql("delete from project_repo where project_id = ? and repo_id = ?").params(projectId, repoId).update();
    }

    /** Sets the container image the repo's runs use; null goes back to the default. */
    public void image(long repoId, String image) {
        jdbc.sql("update repo set image = ? where id = ?").params(image, repoId).update();
    }

    private static Repo repo(java.sql.ResultSet row, int rowNumber) throws java.sql.SQLException {
        return new Repo(row.getLong("id"), row.getLong("github_id"), row.getString("owner"),
                row.getString("name"), row.getBoolean("private"), row.getString("image"));
    }
}
