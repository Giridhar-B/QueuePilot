package com.queuepilot.repository;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.ApiKey;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ApiKeyRepositoryTest {

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private ApiKeyRepository apiKeyRepository;

    @Test
    void shouldSaveAndRetrieveApiKey() {

        // Create and save an account first
        Account account = new Account("QueuePilot Test");
        Account savedAccount = accountRepository.save(account);

        // Create an API key associated with that account
        ApiKey apiKey = new ApiKey(
                savedAccount,
                "Test API Key",
                "qp_test",
                "hashed_test_key_123"
        );

        // Save the API key
        ApiKey savedApiKey = apiKeyRepository.save(apiKey);

        // Retrieve the API key
        ApiKey retrievedApiKey = apiKeyRepository.findById(savedApiKey.getId())
                .orElseThrow();

        // Verify the saved data
        assertThat(retrievedApiKey.getId()).isNotNull();
        assertThat(retrievedApiKey.getName()).isEqualTo("Test API Key");
        assertThat(retrievedApiKey.getKeyPrefix()).isEqualTo("qp_test");
        assertThat(retrievedApiKey.getKeyHash()).isEqualTo("hashed_test_key_123");
        assertThat(retrievedApiKey.getAccount().getId())
                .isEqualTo(savedAccount.getId());
        assertThat(retrievedApiKey.getCreatedAt()).isNotNull();
    }
}