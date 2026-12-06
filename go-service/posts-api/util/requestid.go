package util

import (
	"bytes"
	"crypto/rand"
	"fmt"
	"io"
	"regexp"
	"strings"

	"github.com/labstack/echo/v4"
)

// RequestIDHeader is the header the services use to pass the requestId on (the Java services' baggage field).
const RequestIDHeader = "requestId"

const maxBodyForRequestID = 64 * 1024

var (
	validRequestID     = regexp.MustCompile(`^[A-Za-z0-9._:-]{1,128}$`)
	bodyRequestIDField = regexp.MustCompile(`"requestId"\s*:\s*"([^"]{1,128})"`)
)

// RequestID makes sure every request has a requestId, the same way the Java services do (web-common RequestIdFilter):
// from the requestId header, Istio's x-request-id, a "requestId" field in a JSON body (up to 64 KB), else a new UUID.
// Values that don't look like an id are ignored (no log injection). The id is set on the request header (so the
// access log and downstream calls carry it), on the response header, and in the echo context (RequestIDOf).
func RequestID() echo.MiddlewareFunc {
	return func(next echo.HandlerFunc) echo.HandlerFunc {
		return func(c echo.Context) error {
			req := c.Request()
			id := valid(req.Header.Get(RequestIDHeader))
			if id == "" {
				id = valid(req.Header.Get("x-request-id"))
			}
			if id == "" && isSmallJSONBody(c) {
				body, err := io.ReadAll(req.Body)
				if err == nil {
					req.Body = io.NopCloser(bytes.NewReader(body)) // the handler still gets the whole body
					if m := bodyRequestIDField.FindSubmatch(body); m != nil {
						id = valid(string(m[1]))
					}
				}
			}
			if id == "" {
				id = newUUID()
			}
			req.Header.Set(RequestIDHeader, id)
			c.Response().Header().Set(RequestIDHeader, id)
			c.Set(RequestIDHeader, id)
			return next(c)
		}
	}
}

// RequestIDOf returns the request's requestId (set by RequestID), for log messages.
func RequestIDOf(c echo.Context) string {
	if id, ok := c.Get(RequestIDHeader).(string); ok {
		return id
	}
	return ""
}

func valid(value string) string {
	if validRequestID.MatchString(value) {
		return value
	}
	return ""
}

func isSmallJSONBody(c echo.Context) bool {
	req := c.Request()
	return req.Body != nil && req.ContentLength > 0 && req.ContentLength <= maxBodyForRequestID &&
		strings.HasPrefix(strings.ToLower(req.Header.Get(echo.HeaderContentType)), echo.MIMEApplicationJSON)
}

func newUUID() string {
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		return ""
	}
	b[6] = (b[6] & 0x0f) | 0x40 // version 4
	b[8] = (b[8] & 0x3f) | 0x80 // RFC 4122 variant
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:16])
}
