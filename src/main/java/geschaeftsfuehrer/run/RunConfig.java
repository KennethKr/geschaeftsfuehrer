package geschaeftsfuehrer.run;

import java.nio.file.Path;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import geschaeftsfuehrer.run.DockerSandbox.Limits;
import geschaeftsfuehrer.secrets.ClaudeToken;

@Configuration
public class RunConfig {

    @Bean
    Limits limits(@Value("${geschaeftsfuehrer.runs.max-duration}") Duration total,
            @Value("${geschaeftsfuehrer.runs.max-silence}") Duration silence,
            @Value("${geschaeftsfuehrer.runs.phone-boot}") Duration phoneBoot) {
        return new Limits(total, silence, phoneBoot);
    }

    @Bean
    Colima colima(@Value("${geschaeftsfuehrer.colima.command}") String colima,
            @Value("${geschaeftsfuehrer.data-dir}") Path dataDir,
            @Value("${geschaeftsfuehrer.colima.memory-gb}") int memoryGb) {
        return new Colima(colima, dataDir, memoryGb, Path.of(System.getProperty("user.home")));
    }

    @Bean
    SupabaseStack supabaseStack(@Value("${geschaeftsfuehrer.supabase.command}") String supabase,
            @Value("${geschaeftsfuehrer.docker.command}") String docker, Colima colima) {
        return new SupabaseStack(supabase, docker, colima);
    }

    @Bean
    DockerSandbox dockerSandbox(@Value("${geschaeftsfuehrer.docker.command}") String docker,
            @Value("${geschaeftsfuehrer.data-dir}") Path dataDir, ClaudeToken claudeToken, Limits limits,
            Colima colima) {
        return new DockerSandbox(docker, dataDir, claudeToken::token, limits, colima);
    }
}
