package shiftlead.run;

import java.nio.file.Path;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import shiftlead.github.ClaudeToken;
import shiftlead.run.DockerSandbox.Limits;

@Configuration
class RunConfig {

    @Bean
    Limits limits(@Value("${shiftlead.runs.max-duration}") Duration total,
            @Value("${shiftlead.runs.max-silence}") Duration silence) {
        return new Limits(total, silence);
    }

    @Bean
    DockerSandbox dockerSandbox(@Value("${shiftlead.docker.command}") String docker,
            @Value("${shiftlead.data-dir}") Path dataDir, ClaudeToken claudeToken, Limits limits) {
        return new DockerSandbox(docker, dataDir, claudeToken::token, limits);
    }
}
