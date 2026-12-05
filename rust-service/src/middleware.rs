use actix_web::{
    dev::{forward_ready, Service, ServiceRequest, ServiceResponse, Transform},
    Error, HttpMessage, HttpResponse,
};
use futures::future::LocalBoxFuture;
use jsonwebtoken::{decode, decode_header, Algorithm, DecodingKey, Validation};
use log::{debug, error, info};
use std::env;
use std::future::{ready, Ready};
use std::rc::Rc;
use std::sync::Mutex;
use std::time::{Duration, Instant};
use jwks::Jwks;
use crate::models::Claims;

pub struct JwtAuth {
    pub jwks_validation: bool,
    pub jwks_url: String,
    pub secret_token: String,
    pub algorithm: Algorithm
}

impl JwtAuth {
    pub fn new(jwks_validation: bool, jwks_url: String, secret_token: String, algorithm: Algorithm) -> Self {
        Self {jwks_validation, jwks_url, secret_token, algorithm }
    }
}

impl<S, B> Transform<S, ServiceRequest> for JwtAuth
where
    S: Service<ServiceRequest, Response=ServiceResponse<B>, Error=Error> + 'static,
    S::Future: 'static,
    B: 'static,
{
    type Response = ServiceResponse<B>;
    type Error = Error;
    type InitError = ();
    type Transform = JwtAuthMiddleware<S>;
    type Future = Ready<Result<Self::Transform, Self::InitError>>;

    fn new_transform(&self, service: S) -> Self::Future {
        ready(Ok(JwtAuthMiddleware {
            service: Rc::new(service),
            jwks_validation: self.jwks_validation,
            jwks_url: self.jwks_url.clone(),
            secret_token: self.secret_token.clone(),
            algorithm: self.algorithm.clone()
        }))
    }
}

pub struct JwtAuthMiddleware<S> {
    service: Rc<S>,
    jwks_validation: bool,
    jwks_url: String,
    secret_token: String,
    algorithm: Algorithm
}

impl<S, B> Service<ServiceRequest> for JwtAuthMiddleware<S>
where
    S: Service<ServiceRequest, Response=ServiceResponse<B>, Error=Error> + 'static,
    S::Future: 'static,
    B: 'static,
{
    type Response = ServiceResponse<B>;
    type Error = Error;
    type Future = LocalBoxFuture<'static, Result<Self::Response, Self::Error>>;

    forward_ready!(service);

    fn call(&self, req: ServiceRequest) -> Self::Future {
        let path = req.path().to_string();

        // Skip authentication for actuator endpoints
        if path.starts_with("/actuator") || path.starts_with("/swagger-ui") || path.starts_with("/api-docs") || path.starts_with("/actuator") {
            let service = self.service.clone();
            return Box::pin(async move {
                let res = service.call(req).await?;
                Ok(res)
            });
        }

        let auth_header = req.headers().get("Authorization").and_then(|h| h.to_str().ok());

        if let Some(auth_str) = auth_header {
            if let Some(token) = auth_str.strip_prefix("Bearer ") {
                let token = token.to_string();
                let jwks_validation = self.jwks_validation;
                let jwks_url = self.jwks_url.clone();
                let secret_token = self.secret_token.clone();
                let algorithm = self.algorithm.clone();
                let service = self.service.clone();
                return Box::pin(async move {
                    match validate_token(&token, jwks_validation, jwks_url, secret_token, algorithm).await {
                        Ok(claims) => {
                            info!("JWT validated successfully for user: {}", claims.sub);
                            req.extensions_mut().insert(claims);
                            let res = service.call(req).await?;
                            Ok(res)
                        }
                        Err(e) => {
                            error!("JWT validation failed: {}", e);
                            Err(actix_web::error::ErrorUnauthorized(e))
                        }
                    }
                });
            }
        }

        Box::pin(async move {
            Err(actix_web::error::ErrorUnauthorized("Token not found or invalid"))
        })
    }
}

// JWKS cache: fetched once and reused for JWKS_TTL, instead of a download per request.
const JWKS_TTL: Duration = Duration::from_secs(300);
// A refresh for an unknown kid at most this often, so tokens with made-up kids can't force a fetch per request.
const JWKS_MIN_REFRESH: Duration = Duration::from_secs(30);
static JWKS_CACHE: Mutex<Option<(String, Instant, Jwks)>> = Mutex::new(None);

async fn cached_jwks(jwks_url: &str, unknown_kid: bool) -> Result<Jwks, String> {
    if let Some((url, fetched, jwks)) = JWKS_CACHE.lock().unwrap().as_ref() {
        let max_age = if unknown_kid { JWKS_MIN_REFRESH } else { JWKS_TTL };
        if url == jwks_url && fetched.elapsed() < max_age {
            return Ok(jwks.clone());
        }
    }
    let jwks = Jwks::from_jwks_url(jwks_url).await.map_err(|e| format!("Failed to fetch JWKS: {}", e))?;
    *JWKS_CACHE.lock().unwrap() = Some((jwks_url.to_string(), Instant::now(), jwks.clone()));
    Ok(jwks)
}

async fn validate_token(token: &str, jwks_validation: bool,
                        jwks_url: String, secret_token: String, algorithm: Algorithm) -> Result<Claims, String> {
    // Step 4: Validate the JWT
    let mut validation = Validation::new(algorithm);

    // Set reasonable validation parameters
    validation.validate_exp = true;
    validation.validate_nbf = true;
    // Tokens carry "aud" (the auth server sets it to its issuer); jsonwebtoken rejects any "aud" unless the
    // expected audience is set. JWT_AUDIENCE e.g. https://spendingbetter.com; unset = audience not checked.
    match env::var("JWT_AUDIENCE") {
        Ok(aud) if !aud.is_empty() => validation.set_audience(&[aud]),
        _ => validation.validate_aud = false,
    }
    if jwks_validation {
        // Step 2: the key named by the token's kid, from the cached JWKS
        let kid = decode_header(token)
            .map_err(|e| format!("Failed to decode token header: {}", e))?
            .kid
            .ok_or("Token header has no kid")?;
        let mut jwks = cached_jwks(&jwks_url, false).await?;
        if !jwks.keys.contains_key(&kid) {
            // Unknown kid: the auth server may have a new key
            jwks = cached_jwks(&jwks_url, true).await?;
        }

        // Step 3: Get the specific JWK for this JWT
        let jwk = jwks.keys.get(&kid).ok_or_else(|| format!("No key for kid {}", kid))?;

        let token_data = decode::<Claims>(token, &jwk.decoding_key, &validation)
            .map_err(|e| format!("Failed to decode token: {}", e))?;

        Ok(token_data.claims)
    } else {
        let decoding_key = DecodingKey::from_secret(secret_token.as_bytes());

        let token_data = decode::<Claims>(token, &decoding_key, &validation)
            .map_err(|e| format!("Failed to decode token: {}", e))?;

        Ok(token_data.claims)
    }
}

pub fn check_permissions(claims: &Claims, required_roles: &[&str]) -> bool {
    if let Some(authorities) = &claims.authorities {
        for role in required_roles {
            if authorities.contains(&role.to_string()) {
                return true;
            }
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;
    use jsonwebtoken::{encode, EncodingKey, Header};

    // One test: JWT_AUDIENCE is process-wide, so the cases must not run in parallel.
    #[actix_rt::test]
    async fn audience_is_checked_only_when_configured() {
        let secret = "test-secret".to_string();
        let exp = (chrono::Utc::now().timestamp() + 600) as usize;
        let token = encode(&Header::new(Algorithm::HS256),
                           &serde_json::json!({"sub": "admin@gmail.com", "exp": exp, "aud": "https://spendingbetter.com"}),
                           &EncodingKey::from_secret(secret.as_bytes())).unwrap();
        let validate = || validate_token(&token, false, String::new(), secret.clone(), Algorithm::HS256);

        env::remove_var("JWT_AUDIENCE");
        assert!(validate().await.is_ok(), "aud not checked when JWT_AUDIENCE is unset");

        env::set_var("JWT_AUDIENCE", "https://spendingbetter.com");
        assert!(validate().await.is_ok(), "matching aud accepted");

        env::set_var("JWT_AUDIENCE", "https://other.example");
        assert!(validate().await.unwrap_err().contains("InvalidAudience"), "wrong aud rejected");
        env::remove_var("JWT_AUDIENCE");
    }

    #[actix_rt::test]
    async fn jwks_is_fetched_once_and_cached() {
        use std::io::{Read, Write};
        use std::net::TcpListener;
        use std::sync::atomic::{AtomicUsize, Ordering};
        use std::sync::Arc;

        const JWKS: &str = r#"{"keys":[{"kty":"RSA","e":"AQAB","use":"sig","kid":"test","alg":"RS256","n":"nmqYmCX7sPhW_Heuf2ghNNV1Tvnn3YSGbP_QHfwWtZvTS2PDQcaXlkQ6JlD2V9V3ANdXDXJRr55WMn5StDM8mfc95covSomXgj8SX8ULP0smeK0BvWbHGF8JHI5t0kmXq7i7s2J-jr55XLEqKhjJfGTfbzepLBaV-MnhCptIUfi7kFIBU5ZyCoaeZtBxZOhOe1xiVDBearrNObFA86gplQ_q-3qluIJBiDyAlYCZWnK67Fo1hr0mxc1_BVWcgnD0Qu8c9VUwt-OH8-xLiPJ0va86B1kUmW635qv1584KQfH7nY2zJj0pBtny0eXteKyfugY8vCZz6zxpIo7YtFT7rQ"}]}"#;
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/oauth2/jwks", listener.local_addr().unwrap());
        let hits = Arc::new(AtomicUsize::new(0));
        let counter = hits.clone();
        std::thread::spawn(move || {
            for stream in listener.incoming() {
                let mut stream = stream.unwrap();
                let mut buf = [0u8; 2048];
                let _ = stream.read(&mut buf);
                counter.fetch_add(1, Ordering::SeqCst);
                let _ = write!(stream, "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}", JWKS.len(), JWKS);
            }
        });

        assert!(cached_jwks(&url, false).await.unwrap().keys.contains_key("test"));
        assert!(cached_jwks(&url, false).await.is_ok());
        assert!(cached_jwks(&url, true).await.is_ok(), "unknown kid within 30 s: no new fetch");
        assert_eq!(hits.load(Ordering::SeqCst), 1);
    }
}
