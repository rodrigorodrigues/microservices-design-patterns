package com.microservice.authentication;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.List;

import com.microservice.authentication.autoconfigure.AuthenticationProperties;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RsaJwkSourceTest {
    @Test
    void authorizationServerPublishesTheLoginSigningKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        AuthenticationProperties properties = new AuthenticationProperties();
        properties.setKid("test");

        JWKSource<SecurityContext> source = new AuthenticationServiceApplication().rsaJwkSource(keyPair, properties);
        List<JWK> keys = source.get(new JWKSelector(new JWKMatcher.Builder().build()), null);

        assertThat(keys).hasSize(1);
        assertThat(keys.get(0).getKeyID()).isEqualTo("test");
        assertThat(keys.get(0).isPrivate()).isTrue();
        assertThat(keys.get(0).getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
        assertThat(keys.get(0).getKeyUse()).isEqualTo(KeyUse.SIGNATURE);
        assertThat(keys.get(0).toRSAKey().toRSAPublicKey().getModulus())
            .isEqualTo(((RSAPublicKey) keyPair.getPublic()).getModulus());
    }
}
