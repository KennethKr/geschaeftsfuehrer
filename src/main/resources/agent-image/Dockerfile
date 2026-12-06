# The layer Geschäftsführer puts on top of a repo's base image: the Claude CLI with a Node of its
# own, git and a few command-line tools, the code-quality tools crapper, dryer and mutator, and
# the user the agent runs as. The base image brings the repo's toolchain; nothing here replaces it.
# Geschäftsführer tags each build with a hash of this file and the base image's name, so editing
# this file, or choosing another base, makes the next run build a new image.
ARG BASE=node:22-bookworm-slim
FROM ${BASE}

# Some images end as another user; this layer needs root, and hands over to the agent at the end.
USER root
ENV TERM=dumb LANG=C.UTF-8 LC_ALL=C.UTF-8 DEBIAN_FRONTEND=noninteractive

RUN command -v apt-get >/dev/null \
    || { echo "This base image has no apt-get. Geschäftsführer needs a Debian or Ubuntu based image." >&2; exit 1; }

RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl git jq ripgrep python3 python3-venv xz-utils adb \
        postgresql-client \
    && rm -rf /var/lib/apt/lists/*

# Google ships some Android build tools, such as aapt2, for Intel Linux only. On ARM machines the
# VM runs them through emulation, which needs Intel system libraries in the image. Ubuntu keeps
# those on another mirror than its ARM packages; Debian keeps both on one.
RUN [ "$(dpkg --print-architecture)" = arm64 ] || exit 0; \
    . /etc/os-release; \
    if [ "$ID" = ubuntu ] && [ -f /etc/apt/sources.list.d/ubuntu.sources ]; then \
        sed -i 's/^Types: deb$/Types: deb\nArchitectures: arm64/' /etc/apt/sources.list.d/ubuntu.sources \
        && printf 'Types: deb\nURIs: http://archive.ubuntu.com/ubuntu/\nSuites: %s %s-updates\nComponents: main\nArchitectures: amd64\nSigned-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg\n' \
            "$VERSION_CODENAME" "$VERSION_CODENAME" > /etc/apt/sources.list.d/amd64.sources; \
    elif [ "$ID" = ubuntu ]; then \
        sed -i 's/^deb /deb [arch=arm64] /' /etc/apt/sources.list \
        && printf 'deb [arch=amd64] http://archive.ubuntu.com/ubuntu %s main\ndeb [arch=amd64] http://archive.ubuntu.com/ubuntu %s-updates main\n' \
            "$VERSION_CODENAME" "$VERSION_CODENAME" >> /etc/apt/sources.list; \
    fi; \
    dpkg --add-architecture amd64 \
    && apt-get update \
    && apt-get install -y --no-install-recommends libc6:amd64 libstdc++6:amd64 zlib1g:amd64 \
    && rm -rf /var/lib/apt/lists/*

# A Node only the Claude CLI uses, out of the way of whichever Node the repo itself needs.
# Pinned, so runs do not change behaviour when a new release lands. Bump deliberately.
ARG NODE_VERSION=22.23.5
ARG CLAUDE_CODE_VERSION=2.1.332
RUN arch="$(dpkg --print-architecture)" && case "$arch" in amd64) arch=x64 ;; esac \
    && mkdir -p /opt/geschaeftsfuehrer/node \
    && curl -fsSL "https://nodejs.org/dist/v${NODE_VERSION}/node-v${NODE_VERSION}-linux-${arch}.tar.xz" \
        | tar -xJ --strip-components=1 -C /opt/geschaeftsfuehrer/node \
    && PATH="/opt/geschaeftsfuehrer/node/bin:$PATH" npm install -g --prefix /opt/geschaeftsfuehrer/node \
        @anthropic-ai/claude-code@${CLAUDE_CODE_VERSION} \
    && printf '%s\n' '#!/bin/sh' \
        'cli="$(readlink -f /opt/geschaeftsfuehrer/node/bin/claude)"' \
        'if head -c 2 "$cli" | grep -q "#!"; then exec /opt/geschaeftsfuehrer/node/bin/node "$cli" "$@"; fi' \
        'exec "$cli" "$@"' > /usr/local/bin/claude \
    && chmod +x /usr/local/bin/claude

# The Supabase CLI, for applying migrations to the run's own database. Pinned, like the Claude CLI.
ARG SUPABASE_VERSION=2.90.0
RUN arch="$(dpkg --print-architecture)" \
    && curl -fsSL "https://github.com/supabase/cli/releases/download/v${SUPABASE_VERSION}/supabase_linux_${arch}.tar.gz" \
        | tar -xz -C /usr/local/bin supabase

# crapper (risky functions), dryer (duplication) and mutator (mutation testing), pinned to
# exact commits. They use the repo's own toolchain to measure coverage and run tests.
RUN python3 -m venv /opt/geschaeftsfuehrer/ub-tools \
    && /opt/geschaeftsfuehrer/ub-tools/bin/pip install --no-cache-dir \
        "git+https://github.com/unclebob/crapper@6fd92c4c9bcc56efb64a2f8743d5a2993bcfd42d" \
        "git+https://github.com/unclebob/dryer@66ff6d21a42c04afcad89c78a80066176d1294b0" \
        "git+https://github.com/unclebob/mutator@a5a0cb803b66e0cdb8bf471b3b08af701d424a41" \
    && ln -sf /opt/geschaeftsfuehrer/ub-tools/bin/crapper /opt/geschaeftsfuehrer/ub-tools/bin/dryer \
        /opt/geschaeftsfuehrer/ub-tools/bin/mutator /usr/local/bin/

# The agent is user 1000. Many images already have one with that number: it becomes the agent.
# The skills directory must exist and belong to the agent before Geschäftsführer mounts skills
# into it; otherwise Docker creates ~/.claude as root and the CLI cannot write its own files there.
RUN if getent passwd 1000 >/dev/null; then \
        was="$(getent passwd 1000 | cut -d: -f1)"; \
        [ "$was" = agent ] || usermod --login agent --home /home/agent --move-home "$was"; \
    else \
        useradd --create-home --uid 1000 --shell /bin/bash agent; \
    fi \
    && mkdir -p /repo /home/agent/.claude/skills \
    && chown -R 1000 /repo /home/agent

# Some toolchains write into their own folders as they work: Flutter keeps a cache inside its SDK,
# Gradle installs missing parts into the Android SDK, Cargo keeps its registry in its home. Where
# the base image names such a folder, it becomes the agent's. That copies the folder into this
# layer, so an image with a large SDK grows by about the SDK's size.
RUN for home in "$FLUTTER_ROOT" "$FLUTTER_HOME" "$ANDROID_HOME" "$ANDROID_SDK_ROOT" "$CARGO_HOME" "$RUSTUP_HOME"; do \
        if [ -n "$home" ] && [ -d "$home" ] && [ "$(stat -c %u "$home")" != 1000 ]; then chown -R 1000 "$home"; fi; \
    done

USER 1000
ENV HOME=/home/agent USER=agent
WORKDIR /repo
RUN git config --global --add safe.directory /repo

# No core dumps into the mounted clone.
ENTRYPOINT ["/bin/sh", "-c", "ulimit -c 0; exec \"$@\"", "--"]
CMD []
