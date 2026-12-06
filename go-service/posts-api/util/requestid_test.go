package util

import (
	"io"
	"net/http"
	"net/http/httptest"
	"regexp"
	"strings"
	"testing"

	"github.com/labstack/echo/v4"
)

// run sends the request through RequestID and returns the requestId the handler saw (request header and context),
// the response header, and the body the handler read.
func run(t *testing.T, req *http.Request) (seenHeader, seenContext, responseHeader, body string) {
	t.Helper()
	e := echo.New()
	rec := httptest.NewRecorder()
	c := e.NewContext(req, rec)
	handler := RequestID()(func(c echo.Context) error {
		seenHeader = c.Request().Header.Get(RequestIDHeader)
		seenContext = RequestIDOf(c)
		b, _ := io.ReadAll(c.Request().Body)
		body = string(b)
		return nil
	})
	if err := handler(c); err != nil {
		t.Fatal(err)
	}
	return seenHeader, seenContext, rec.Header().Get(RequestIDHeader), body
}

func TestRequestIDHeaderComesFirst(t *testing.T) {
	req := httptest.NewRequest(http.MethodGet, "/api/posts", nil)
	req.Header.Set("requestId", "from-header")
	req.Header.Set("x-request-id", "from-istio")

	h, ctx, resp, _ := run(t, req)
	if h != "from-header" || ctx != "from-header" || resp != "from-header" {
		t.Fatalf("got header=%q context=%q response=%q", h, ctx, resp)
	}
}

func TestFallsBackToIstiosRequestID(t *testing.T) {
	req := httptest.NewRequest(http.MethodGet, "/api/posts", nil)
	req.Header.Set("x-request-id", "a1b2c3d4-istio")

	if h, _, _, _ := run(t, req); h != "a1b2c3d4-istio" {
		t.Fatalf("got %q", h)
	}
}

func TestReadsItFromTheJSONBodyAndKeepsTheBody(t *testing.T) {
	body := `{"name":"post","requestId":"from-body-42"}`
	req := httptest.NewRequest(http.MethodPost, "/api/posts", strings.NewReader(body))
	req.Header.Set(echo.HeaderContentType, echo.MIMEApplicationJSON)

	h, _, _, seenBody := run(t, req)
	if h != "from-body-42" {
		t.Fatalf("got %q", h)
	}
	if seenBody != body {
		t.Fatalf("handler got body %q", seenBody)
	}
}

func TestGeneratesOneAndIgnoresValuesThatAreNotIDs(t *testing.T) {
	req := httptest.NewRequest(http.MethodGet, "/api/posts", nil)
	req.Header.Set("requestId", "evil\nINFO forged log line")

	h, _, _, _ := run(t, req)
	if !regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$`).MatchString(h) {
		t.Fatalf("expected a generated UUID, got %q", h)
	}
}
