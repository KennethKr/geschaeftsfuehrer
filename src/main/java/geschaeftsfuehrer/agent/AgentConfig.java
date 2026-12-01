package geschaeftsfuehrer.agent;

import java.time.Clock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import geschaeftsfuehrer.secrets.SecretStore;

@Configuration
@EnableScheduling
public class AgentConfig {

    /** The Mac's own time and zone: a schedule of 06:00 means 06:00 here, summer and winter. */
    @Bean
    Clock clock() {
        return Clock.systemDefaultZone();
    }

    /** App keys go in the keychain, unless the keychain is switched off: then they last as long as Geschäftsführer runs. */
    @Bean
    SecretStore secretStore(@Value("${geschaeftsfuehrer.github.keychain}") boolean keychain) {
        return keychain ? new SecretStore.InKeychain() : new SecretStore.InMemory();
    }
}
