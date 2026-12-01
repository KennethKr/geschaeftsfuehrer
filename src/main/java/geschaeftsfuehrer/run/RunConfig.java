package geschaeftsfuehrer.run;

import java.nio.file.Path;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import geschaeftsfuehrer.github.ClaudeToken;
import geschaeftsfuehrer.run.DockerSandbox.Limits;

@Configuration
class RunConfig {

    @Bean
    Limits limits(@Value("${geschaeftsfuehrer.runs.max-duration}") Duration total,
            @Value("${geschaeftsfuehrer.runs.max-silence}") Duration silence) {
        return new Limits(total, silence);
    }

    @Bean
    DockerSandbox dockerSandbox(@Value("${geschaeftsfuehrer.docker.command}") String docker,
            @Value("${geschaeftsfuehrer.data-dir}") Path dataDir, ClaudeToken claudeToken, Limits limits) {
        return new DockerSandbox(docker, dataDir, claudeToken::token, limits);
    }
}
