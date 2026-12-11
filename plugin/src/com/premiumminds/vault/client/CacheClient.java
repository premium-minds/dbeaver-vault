package com.premiumminds.vault.client;

final class CacheClient implements VaultClient {

    private final String address;
    private final VaultClientImpl client;

    CacheClient(String address, VaultClientImpl client) {
        this.address = address;
        this.client = client;
    }

    @Override
    public Credentials getCredentials(String secret, Request credentialsRequest) {

        final var key = new CacheKey(address, secret, credentialsRequest);

        return Cache.compute(key, (k, v) -> {
            try {
                if (v != null && v.isValid()) {
                    return v;
                }
                return client.getCredentials(secret, k.request());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }
}
