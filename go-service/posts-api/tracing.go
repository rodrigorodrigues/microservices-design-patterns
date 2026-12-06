package main

import (
	"context"
	"os"

	"github.com/labstack/gommon/log"
	"go.opentelemetry.io/otel"
	"go.opentelemetry.io/otel/exporters/otlp/otlptrace/otlptracegrpc"
	"go.opentelemetry.io/otel/propagation"
	"go.opentelemetry.io/otel/sdk/resource"
	sdktrace "go.opentelemetry.io/otel/sdk/trace"
	semconv "go.opentelemetry.io/otel/semconv/v1.26.0"
)

// initTracing sets up OpenTelemetry (it replaces the old Jaeger client, which started a new trace per request):
// incoming W3C traceparent/baggage are continued (otelecho middleware) and injected on outgoing calls (otelhttp),
// spans go to the collector over OTLP. Configured by the standard env vars: OTEL_EXPORTER_OTLP_ENDPOINT,
// OTEL_SERVICE_NAME (default go-service), OTEL_TRACES_SAMPLER... Without an endpoint no spans are exported, but the
// trace context is still propagated. Returns the shutdown function (flushes pending spans).
func initTracing(ctx context.Context) func(context.Context) error {
	otel.SetTextMapPropagator(propagation.NewCompositeTextMapPropagator(propagation.TraceContext{}, propagation.Baggage{}))

	if os.Getenv("OTEL_EXPORTER_OTLP_ENDPOINT") == "" && os.Getenv("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT") == "" {
		log.Info("OTEL_EXPORTER_OTLP_ENDPOINT not set: trace context is propagated, spans are not exported")
		return func(context.Context) error { return nil }
	}
	exporter, err := otlptracegrpc.New(ctx)
	if err != nil {
		log.Warn("OpenTelemetry exporter not created, spans are not exported: ", err)
		return func(context.Context) error { return nil }
	}
	// OTEL_SERVICE_NAME / OTEL_RESOURCE_ATTRIBUTES (resource.Default) override the default name
	res, err := resource.Merge(resource.NewSchemaless(semconv.ServiceName("go-service")), resource.Default())
	if err != nil {
		res = resource.Default()
	}
	provider := sdktrace.NewTracerProvider(sdktrace.WithBatcher(exporter), sdktrace.WithResource(res))
	otel.SetTracerProvider(provider)
	return provider.Shutdown
}
