package shiftlead;

import shiftlead.github.RepoRef;

/** A GitHub repo as we last saw it. {@code githubId} is its identity; owner and name are for display. */
record Repo(long id, long githubId, String owner, String name, boolean isPrivate) {

    RepoRef ref() {
        return new RepoRef(owner, name);
    }

    public String fullName() {
        return owner + "/" + name;
    }

    public String url() {
        return "https://github.com/" + fullName();
    }
}
