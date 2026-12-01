package geschaeftsfuehrer.run;

import java.util.regex.Pattern;

/**
 * What may be given as a model: a short name such as {@code opus}, or a full model id.
 * Deliberately narrow, because the value travels into a container's environment.
 */
public final class ModelName {

    public static final String PROBLEM = "That does not look like a model name, such as opus, sonnet, haiku or a full model id.";

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._\\[\\]-]{0,99}");

    private ModelName() {}

    public static boolean valid(String name) {
        return NAME.matcher(name).matches();
    }
}
