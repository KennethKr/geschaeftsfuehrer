package geschaeftsfuehrer;

/**
 * @param boardUrl the Projects board whose columns are this project's issue states, or null
 * @param identity who the project acts as on GitHub: "token" for the personal token, "app" for
 *                 its organisation's GitHub App
 */
record Project(long id, String name, String boardUrl, String identity) {

    static final String TOKEN = "token";
    static final String APP = "app";

    public boolean usesApp() {
        return APP.equals(identity);
    }
}
