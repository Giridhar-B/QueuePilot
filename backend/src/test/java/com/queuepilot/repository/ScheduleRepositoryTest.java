package com.queuepilot.repository;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.Schedule;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ScheduleRepositoryTest {

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private ScheduleRepository scheduleRepository;

    @Test
    void shouldSaveAndRetrieveSchedule() {

        // Create and save an account
        Account account = accountRepository.save(
                new Account("QueuePilot Test")
        );

        // Create a schedule payload
        Map<String, Object> payload = Map.of(
                "to", "test@example.com",
                "subject", "Scheduled Email"
        );

        // Create a schedule
        Schedule schedule = new Schedule(
                account,
                "Daily Email",
                "EMAIL",
                payload,
                "CRON",
                "0 0 9 * * *",
                "Asia/Kolkata",
                "ACTIVE"
        );

        // Save the schedule
        Schedule savedSchedule = scheduleRepository.save(schedule);

        // Retrieve the schedule
        Schedule retrievedSchedule = scheduleRepository
                .findById(savedSchedule.getId())
                .orElseThrow();

        // Verify the saved data
        assertThat(retrievedSchedule.getId()).isNotNull();
        assertThat(retrievedSchedule.getName()).isEqualTo("Daily Email");
        assertThat(retrievedSchedule.getJobType()).isEqualTo("EMAIL");
        assertThat(retrievedSchedule.getScheduleType()).isEqualTo("CRON");
        assertThat(retrievedSchedule.getTimezone()).isEqualTo("Asia/Kolkata");
        assertThat(retrievedSchedule.getStatus()).isEqualTo("ACTIVE");
        assertThat(retrievedSchedule.getPayload()).containsEntry(
                "to", "test@example.com"
        );
        assertThat(retrievedSchedule.getCreatedAt()).isNotNull();
        assertThat(retrievedSchedule.getUpdatedAt()).isNotNull();
    }
}