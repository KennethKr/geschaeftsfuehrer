package geschaeftsfuehrer.project;

/**
 * @param boardUrl the Projects board whose columns are this project's issue states, or null
 * @param identity who the project acts as on GitHub: "token" for the personal token, "app" for
 *                 its organisation's GitHub App
 */
public record Project(long id, String name, String boardUrl, String identity) {

    public static final String TOKEN = "token";
    public static final String APP = "app";

    public boolean usesApp() {
        return APP.equals(identity);
    }
}
