package dev.senso.core.identity.internal.web;

import com.nimbusds.jose.jwk.JWKSet;
import dev.senso.core.identity.internal.security.JwtKeyProvider;
import dev.senso.core.shared.role.ApiRole;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

/** Публичные ключи подписи. Путь discovery расположен вне префикса REST API. */
@Controller
@ApiRole
public class JwksController {

    private final Map<String, Object> publicKeys;

    public JwksController(JwtKeyProvider keys) {
        this.publicKeys = new JWKSet(keys.jwkBuilder().build()).toJSONObject();
    }

    @GetMapping(value = "/.well-known/jwks.json", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public Map<String, Object> publicKeys() {
        return publicKeys;
    }
}
