package com.premiumminds.vault.client;

public interface Credentials {
    String username();
    String password();

    default boolean isValid(){
        return true;
    }
}
