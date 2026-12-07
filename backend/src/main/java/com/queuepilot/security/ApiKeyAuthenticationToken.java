package com.queuepilot.security;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;

import java.util.UUID;

public class ApiKeyAuthenticationToken extends AbstractAuthenticationToken {

    private final UUID accountId;
    private final String apiKeyHash;

    public ApiKeyAuthenticationToken(
            UUID accountId,
            String apiKeyHash
    ) {
        super(AuthorityUtils.createAuthorityList("ROLE_API"));

        this.accountId = accountId;
        this.apiKeyHash = apiKeyHash;

        setAuthenticated(true);
    }

    @Override
    public Object getCredentials() {
        return null;
    }

    @Override
    public Object getPrincipal() {
        return accountId;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public String getApiKeyHash() {
        return apiKeyHash;
    }
}