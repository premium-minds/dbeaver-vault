package com.premiumminds.vault.client;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

public class Cache {

    private static final Map<CacheKey, Credentials> secretsCache = new ConcurrentHashMap<>();

    static Credentials compute(CacheKey key, BiFunction<CacheKey, Credentials, Credentials> remappingFunction){
        return secretsCache.compute(key, remappingFunction);
    }

    public static void clear(){
        secretsCache.clear();
    }
}
