package shiftlead;

import java.time.Clock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
class AgentConfig {

    /** The Mac's own time and zone: a schedule of 06:00 means 06:00 here, summer and winter. */
    @Bean
    Clock clock() {
        return Clock.systemDefaultZone();
    }

    /** App keys go in the keychain, unless the keychain is switched off: then they last as long as Shiftlead runs. */
    @Bean
    SecretStore secretStore(@Value("${shiftlead.github.keychain}") boolean keychain) {
        return keychain ? new SecretStore.InKeychain() : new SecretStore.InMemory();
    }
}
