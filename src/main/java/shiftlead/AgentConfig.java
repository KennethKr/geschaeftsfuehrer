package shiftlead;

import java.time.Clock;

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
}
