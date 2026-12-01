# The default image for Geschäftsführer runs: git, Node, the Claude CLI, and the code-quality tools
# crapper, dryer and mutator. Geschäftsführer tags each build with a hash of this file, so editing
# it makes the next run build a new image.
# A repo that needs its own toolchain names an image built on top of this one:
#
#   FROM geschaeftsfuehrer-agent:latest
#   USER root
#   RUN apt-get update && apt-get install -y --no-install-recommends maven && rm -rf /var/lib/apt/lists/*
#   USER agent
FROM debian:bookworm-slim

ENV TERM=dumb LANG=C.UTF-8 LC_ALL=C.UTF-8

RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl git jq ripgrep python3 python3-venv \
    && curl -fsSL https://deb.nodesource.com/setup_22.x | bash - \
    && apt-get install -y --no-install-recommends nodejs \
    && rm -rf /var/lib/apt/lists/*

# Pinned, so runs do not change behaviour when a new release lands. Bump deliberately.
ARG CLAUDE_CODE_VERSION=2.1.332
RUN npm install -g @anthropic-ai/claude-code@${CLAUDE_CODE_VERSION}

# crapper (risky functions), dryer (duplication) and mutator (mutation testing), pinned to
# exact commits. They need the project's own toolchain to measure coverage and run tests,
# which a repo's own image adds.
RUN python3 -m venv /opt/ub-tools \
    && /opt/ub-tools/bin/pip install --no-cache-dir \
        "git+https://github.com/unclebob/crapper@6fd92c4c9bcc56efb64a2f8743d5a2993bcfd42d" \
        "git+https://github.com/unclebob/dryer@66ff6d21a42c04afcad89c78a80066176d1294b0" \
        "git+https://github.com/unclebob/mutator@a5a0cb803b66e0cdb8bf471b3b08af701d424a41" \
    && ln -s /opt/ub-tools/bin/crapper /opt/ub-tools/bin/dryer /opt/ub-tools/bin/mutator /usr/local/bin/

# The skills directory must exist and belong to the agent before Geschäftsführer mounts skills into it;
# otherwise Docker creates ~/.claude as root and the CLI cannot write its own files there.
RUN useradd --create-home --uid 1000 --shell /bin/bash agent \
    && mkdir -p /repo /home/agent/.claude/skills \
    && chown -R agent:agent /repo /home/agent

USER agent
WORKDIR /repo
RUN git config --global --add safe.directory /repo

# No core dumps into the mounted clone.
ENTRYPOINT ["/bin/sh", "-c", "ulimit -c 0; exec \"$@\"", "--"]
