# The default image for Shiftlead runs: git, Node and the Claude CLI.
# A repo that needs its own toolchain names an image built on top of this one:
#
#   FROM shiftlead-agent:latest
#   USER root
#   RUN apt-get update && apt-get install -y --no-install-recommends maven && rm -rf /var/lib/apt/lists/*
#   USER agent
FROM debian:bookworm-slim

ENV TERM=dumb LANG=C.UTF-8 LC_ALL=C.UTF-8

RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl git jq ripgrep \
    && curl -fsSL https://deb.nodesource.com/setup_22.x | bash - \
    && apt-get install -y --no-install-recommends nodejs \
    && rm -rf /var/lib/apt/lists/*

# Pinned, so runs do not change behaviour when a new release lands. Bump deliberately.
ARG CLAUDE_CODE_VERSION=2.1.243
RUN npm install -g @anthropic-ai/claude-code@${CLAUDE_CODE_VERSION}

# The skills directory must exist and belong to the agent before Shiftlead mounts skills into it;
# otherwise Docker creates ~/.claude as root and the CLI cannot write its own files there.
RUN useradd --create-home --uid 1000 --shell /bin/bash agent \
    && mkdir -p /repo /home/agent/.claude/skills \
    && chown -R agent:agent /repo /home/agent

USER agent
WORKDIR /repo
RUN git config --global --add safe.directory /repo

# No core dumps into the mounted clone.
ENTRYPOINT ["/bin/sh", "-c", "ulimit -c 0; exec \"$@\"", "--"]
