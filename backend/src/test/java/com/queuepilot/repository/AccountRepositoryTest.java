// package com.queuepilot.repository;

// import com.queuepilot.entity.Account;

// import org.junit.jupiter.api.Test;
// import org.springframework.beans.factory.annotation.Autowired;
// import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;

// import static org.assertj.core.api.Assertions.assertThat;

// @DataJpaTest
// class AccountRepositoryTest {

//     @Autowired
//     private AccountRepository accountRepository;

//     @Test
//     void shouldSaveAndRetrieveAccount() {
//         // Create an account
//         Account account = new Account();
//         account.setName("QueuePilot Test");

//         // Save it to PostgreSQL
//         Account savedAccount = accountRepository.save(account);

//         // Retrieve it using its generated ID
//         Account retrievedAccount = accountRepository.findById(savedAccount.getId())
//                 .orElseThrow();

//         // Verify the saved data
//         assertThat(retrievedAccount.getId()).isNotNull();
//         assertThat(retrievedAccount.getName()).isEqualTo("QueuePilot Test");
//         assertThat(retrievedAccount.getCreatedAt()).isNotNull();
//         assertThat(retrievedAccount.getUpdatedAt()).isNotNull();
//     }
// }



package com.queuepilot.repository;

import com.queuepilot.entity.Account;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class AccountRepositoryTest {

    @Autowired
    private AccountRepository accountRepository;

    @Test
    void shouldSaveAndRetrieveAccount() {
        // Create an account
        Account account = new Account("QueuePilot Test");

        // Save it to PostgreSQL
        Account savedAccount = accountRepository.save(account);

        // Retrieve it using its generated ID
        Account retrievedAccount = accountRepository.findById(savedAccount.getId())
                .orElseThrow();

        // Verify the saved data
        assertThat(retrievedAccount.getId()).isNotNull();
        assertThat(retrievedAccount.getName()).isEqualTo("QueuePilot Test");
        assertThat(retrievedAccount.getCreatedAt()).isNotNull();
        assertThat(retrievedAccount.getUpdatedAt()).isNotNull();
    }
}