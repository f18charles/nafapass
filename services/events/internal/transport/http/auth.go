package httpapi

import (
	"crypto/rsa"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"math/big"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/f18charles/nafapass/services/events/internal/config"
	"github.com/f18charles/nafapass/services/events/internal/ids"
	"github.com/golang-jwt/jwt/v5"
)

var errUnauthenticated = errors.New("unauthenticated")

type AuthContext struct {
	Subject string
	OrgID   string
}

type Claims struct {
	OrgID string `json:"org_id"`
	jwt.RegisteredClaims
}

type jwkKey struct {
	Kty string `json:"kty"`
	Kid string `json:"kid"`
	N   string `json:"n"`
	E   string `json:"e"`
}

type AuthVerifier struct {
	config config.Config
	client *http.Client
	mu     sync.RWMutex
	keys   []jwkKey
	at     time.Time
}

func NewAuthVerifier(cfg config.Config) *AuthVerifier {
	return &AuthVerifier{
		config: cfg,
		client: &http.Client{Timeout: 5 * time.Second},
	}
}

func (v *AuthVerifier) authenticate(r *http.Request) (AuthContext, error) {
	if v.config.AuthDisabled {
		return AuthContext{Subject: v.config.DevUserID, OrgID: v.config.DevOrgID}, nil
	}
	header := r.Header.Get("Authorization")
	if !strings.HasPrefix(header, "Bearer ") && !strings.HasPrefix(header, "bearer ") {
		return AuthContext{}, errUnauthenticated
	}
	tokenString := strings.TrimSpace(header[len("Bearer "):])
	if tokenString == "" {
		return AuthContext{}, errUnauthenticated
	}
	claims := &Claims{}
	options := []jwt.ParserOption{}
	if v.config.AuthIssuer != "" {
		options = append(options, jwt.WithIssuer(v.config.AuthIssuer))
	}
	token, err := jwt.ParseWithClaims(tokenString, claims, func(token *jwt.Token) (any, error) {
		switch token.Method.(type) {
		case *jwt.SigningMethodHMAC:
			if v.config.AuthJWTHMACSecret == "" {
				return nil, fmt.Errorf("HMAC verification is not configured")
			}
			return []byte(v.config.AuthJWTHMACSecret), nil
		case *jwt.SigningMethodRSA:
			kid, _ := token.Header["kid"].(string)
			return v.rsaKey(r, kid)
		default:
			return nil, fmt.Errorf("unsupported signing method")
		}
	}, options...)
	if err != nil || !token.Valid {
		return AuthContext{}, errUnauthenticated
	}
	if claims.ExpiresAt == nil {
		return AuthContext{}, errUnauthenticated
	}
	if claims.Subject == "" || !ids.Valid(claims.OrgID) {
		return AuthContext{}, errUnauthenticated
	}
	return AuthContext{Subject: claims.Subject, OrgID: claims.OrgID}, nil
}

func (v *AuthVerifier) rsaKey(r *http.Request, kid string) (*rsa.PublicKey, error) {
	keys, err := v.jwks(r)
	if err != nil {
		return nil, err
	}
	for _, key := range keys {
		if key.Kty != "RSA" {
			continue
		}
		if kid != "" && key.Kid != kid {
			continue
		}
		nBytes, err := base64.RawURLEncoding.DecodeString(key.N)
		if err != nil {
			return nil, err
		}
		eBytes, err := base64.RawURLEncoding.DecodeString(key.E)
		if err != nil {
			return nil, err
		}
		e := 0
		for _, b := range eBytes {
			e = e<<8 | int(b)
		}
		if e == 0 {
			return nil, fmt.Errorf("invalid RSA exponent")
		}
		return &rsa.PublicKey{N: new(big.Int).SetBytes(nBytes), E: e}, nil
	}
	return nil, fmt.Errorf("signing key not found")
}

func (v *AuthVerifier) jwks(r *http.Request) ([]jwkKey, error) {
	v.mu.RLock()
	if len(v.keys) > 0 && time.Since(v.at) < 5*time.Minute {
		keys := v.keys
		v.mu.RUnlock()
		return keys, nil
	}
	v.mu.RUnlock()
	if v.config.AuthJWKSURL == "" {
		return nil, fmt.Errorf("JWKS verification is not configured")
	}
	req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, v.config.AuthJWKSURL, nil)
	if err != nil {
		return nil, err
	}
	resp, err := v.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("JWKS endpoint returned %d", resp.StatusCode)
	}
	var body struct {
		Keys []jwkKey `json:"keys"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&body); err != nil {
		return nil, err
	}
	v.mu.Lock()
	v.keys = body.Keys
	v.at = time.Now()
	v.mu.Unlock()
	return body.Keys, nil
}
