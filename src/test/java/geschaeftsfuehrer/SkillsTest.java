package geschaeftsfuehrer;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;

/** The skill library, over real HTTP. */
class SkillsTest extends AppTestBase {

    static final String INSTRUCTIONS = "# Triage\n\nRead the issue & its <comments>.\n\n- label it\n- reply";

    @Test
    void theLibraryStartsEmpty() {
        HttpResponse<String> library = get("/skills");

        assertThat(library.statusCode()).isEqualTo(200);
        assertThat(library.body()).contains("No skills yet");
    }

    @Test
    void everyPageLinksToProjectsAndSkills() {
        long skill = createTriage();

        for (String page : new String[] {"/", "/skills", "/skills/new", "/skills/" + skill}) {
            assertThat(get(page).body()).as(page).contains("<nav").contains("href=\"/\"").contains("href=\"/skills\"");
        }
    }

    @Test
    void creatingASkillListsItWithItsDescription() {
        HttpResponse<String> created = post("/skills",
                "name", "triage", "description", "Sorts new issues.", "instructions", INSTRUCTIONS);

        assertThat(created.statusCode()).isEqualTo(200);
        assertThat(created.uri().getPath()).isEqualTo("/skills");
        assertThat(created.body())
                .contains(">triage<")
                .contains("Sorts new issues.")
                .contains("href=\"/skills/" + onlySkillId() + "\"")
                .doesNotContain("No skills yet");
    }

    @Test
    void skillsAreListedByName() {
        create("triage");
        create("fix-ci");

        String library = get("/skills").body();

        assertThat(library.indexOf(">fix-ci<")).isPositive().isLessThan(library.indexOf(">triage<"));
    }

    @Test
    void instructionsAreStoredExactlyAndShownEscaped() {
        long skill = createTriage();

        assertThat(jdbc.sql("select instructions from skill").query(String.class).single()).isEqualTo(INSTRUCTIONS);
        assertThat(get("/skills/" + skill).body())
                .contains("value=\"triage\"")
                .contains("value=\"Sorts new issues.\"")
                .contains("Read the issue &amp; its &lt;comments&gt;.")
                .doesNotContain("<comments>");
    }

    @Test
    void aSkillCanNameTheModelItRunsOn() {
        post("/skills", "name", "triage", "description", "Sorts.", "instructions", "Do it.", "model", " haiku ");
        long skill = onlySkillId();

        assertThat(get("/skills/" + skill).body()).contains("name=\"model\"").contains("value=\"haiku\"")
                .contains("<option value=\"opus\"");
        assertThat(get("/skills").body()).contains("haiku");

        post("/skills/" + skill, "name", "triage", "description", "Sorts.", "instructions", "Do it.", "model", "");

        assertThat(jdbc.sql("select model from skill").query(String.class).optional()).isEmpty();
    }

    @Test
    void aSkillWithAModelThatIsNotAModelNameIsRejected() {
        HttpResponse<String> rejected = post("/skills", "name", "triage", "description", "Sorts.",
                "instructions", "Do it.", "model", "opus; rm -rf /");

        assertThat(rejected.statusCode()).isEqualTo(422);
        assertThat(rejected.body()).contains("does not look like a model name").contains("value=\"opus; rm -rf /\"");
        assertThat(count("skill")).isZero();
    }

    @Test
    void aSkillCanBeEditedAndRenamed() {
        long skill = createTriage();

        HttpResponse<String> saved = post("/skills/" + skill,
                "name", "sort-issues", "description", "Labels and replies.", "instructions", "Label it.");

        assertThat(saved.statusCode()).isEqualTo(200);
        assertThat(saved.uri().getPath()).isEqualTo("/skills");
        assertThat(saved.body()).contains(">sort-issues<").contains("Labels and replies.").doesNotContain(">triage<");
        assertThat(get("/skills/" + skill).body()).contains("Label it.").doesNotContain("Read the issue");
        assertThat(count("skill")).isEqualTo(1);
    }

    @Test
    void savingASkillUnderItsOwnNameIsFine() {
        long skill = createTriage();

        HttpResponse<String> saved = post("/skills/" + skill,
                "name", "triage", "description", "Sorts new issues.", "instructions", "Changed.");

        assertThat(saved.statusCode()).isEqualTo(200);
        assertThat(get("/skills/" + skill).body()).contains("Changed.");
    }

    @Test
    void aSkillNeedsANameADescriptionAndInstructions() {
        HttpResponse<String> rejected = post("/skills", "name", " ", "description", "", "instructions", "  \n ");

        assertThat(rejected.statusCode()).isEqualTo(422);
        assertThat(rejected.body())
                .contains("A skill needs a name.")
                .contains("A skill needs a description.")
                .contains("A skill needs instructions.");
        assertThat(count("skill")).isZero();
    }

    @Test
    void aRejectedFormKeepsWhatWasTyped() {
        HttpResponse<String> rejected = post("/skills",
                "name", "Triage Issues", "description", "Sorts new issues.", "instructions", INSTRUCTIONS);

        assertThat(rejected.statusCode()).isEqualTo(422);
        assertThat(rejected.body())
                .contains("lowercase letters, digits and hyphens")
                .contains("value=\"Triage Issues\"")
                .contains("value=\"Sorts new issues.\"")
                .contains("- label it")
                .contains("action=\"/skills\"")
                .doesNotContain("A skill needs");
        assertThat(count("skill")).isZero();
    }

    @Test
    void aDescriptionIsOneLine() {
        HttpResponse<String> rejected = post("/skills",
                "name", "triage", "description", "Sorts new issues.\nAnd more.", "instructions", INSTRUCTIONS);

        assertThat(rejected.statusCode()).isEqualTo(422);
        assertThat(rejected.body()).contains("one line");
    }

    @Test
    void aSkillNameCanOnlyBeUsedOnce() {
        createTriage();

        HttpResponse<String> again = post("/skills",
                "name", "triage", "description", "Another.", "instructions", "Other.");

        assertThat(again.statusCode()).isEqualTo(422);
        assertThat(again.body()).contains("There is already a skill called").contains("value=\"Another.\"");
        assertThat(count("skill")).isEqualTo(1);
    }

    @Test
    void aSkillCannotBeRenamedToATakenName() {
        createTriage();
        long other = create("fix-ci");

        HttpResponse<String> rejected = post("/skills/" + other,
                "name", "triage", "description", "Fixes CI.", "instructions", "Fix it.");

        assertThat(rejected.statusCode()).isEqualTo(422);
        assertThat(rejected.body())
                .contains("There is already a skill called")
                .contains("action=\"/skills/" + other + "\"");
        assertThat(get("/skills").body()).contains(">fix-ci<");
    }

    @Test
    void aBadEditIsRejectedAndChangesNothing() {
        long skill = createTriage();

        HttpResponse<String> rejected = post("/skills/" + skill,
                "name", "Not A Slug", "description", "Sorts new issues.", "instructions", "Changed.");

        assertThat(rejected.statusCode()).isEqualTo(422);
        assertThat(rejected.body()).contains("action=\"/skills/" + skill + "\"").contains("Delete");
        assertThat(jdbc.sql("select instructions from skill").query(String.class).single()).isEqualTo(INSTRUCTIONS);
    }

    @Test
    void deletingASkillRemovesItAfterAConfirmation() {
        long skill = createTriage();
        create("fix-ci");
        assertThat(get("/skills/" + skill).body()).contains("confirm(");

        HttpResponse<String> deleted = post("/skills/" + skill + "/delete");

        assertThat(deleted.statusCode()).isEqualTo(200);
        assertThat(deleted.uri().getPath()).isEqualTo("/skills");
        assertThat(deleted.body()).contains(">fix-ci<").doesNotContain(">triage<");
    }

    @Test
    void aNewSkillHasNothingToDelete() {
        assertThat(get("/skills/new").body()).contains("action=\"/skills\"").doesNotContain("Delete");
    }

    @Test
    void anUnknownSkillIsNotFound() {
        assertThat(get("/skills/999").statusCode()).isEqualTo(404);
        assertThat(post("/skills/999", "name", "ghost", "description", "Boo.", "instructions", "Boo.").statusCode())
                .isEqualTo(404);
        assertThat(post("/skills/999/delete").statusCode()).isEqualTo(404);
    }

    private long createTriage() {
        post("/skills", "name", "triage", "description", "Sorts new issues.", "instructions", INSTRUCTIONS);
        return onlySkillId();
    }

    private long create(String name) {
        post("/skills", "name", name, "description", "Does " + name + ".", "instructions", "Do " + name + ".");
        return jdbc.sql("select id from skill where name = ?").param(name).query(Long.class).single();
    }

    private long onlySkillId() {
        return jdbc.sql("select id from skill").query(Long.class).single();
    }
}
