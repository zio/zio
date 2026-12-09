# OpenTracing Example

> :::caution
> OpenTracing is deprecated upstream. See [OpenTracing](opentracing.md) for the module reference. New projects should use the OpenTelemetry module instead.
> :::

You can find the source code [here](https://github.com/zio/zio-telemetry/tree/series/2.x/opentracing-example).

Firstly, start [Jaeger](https://www.jaegertracing.io) by running the following command:
```bash
docker run --rm -it \
  -e COLLECTOR_ZIPKIN_HOST_PORT=:9411 \
  -p 5775:5775/udp \
  -p 6831:6831/udp \
  -p 6832:6832/udp \
  -p 5778:5778 \
  -p 16686:16686 \
  -p 14268:14268 \
  -p 9411:9411 \
  jaegertracing/all-in-one:1.36
```

To check that it is running properly, visit [Jaeger UI](http://localhost:16686/). More information can be found in the [Jaeger getting started guide](https://www.jaegertracing.io/docs/latest/getting-started/).

The application contains two services:

1. [Proxy](https://github.com/zio/zio-telemetry/blob/series/2.x/opentracing-example/src/main/scala/zio/telemetry/opentracing/example/ProxyApp.scala) service
2. [Backend](https://github.com/zio/zio-telemetry/blob/series/2.x/opentracing-example/src/main/scala/zio/telemetry/opentracing/example/BackendApp.scala) service

### Proxy Service

Represents the entry point of the distributed system example. It exposes the `/statuses` endpoint which returns a list of system's services statuses.

The service consists of `ProxyHttpServer` and `ProxyHttpApp`.

#### ProxyApp

To start the service, run:
```bash
sbt "opentracingExample/runMain zio.telemetry.opentracing.example.ProxyApp"
```

If the server has started properly, the console outputs:
```bash
running zio.telemetry.opentracing.example.ProxyApp
```

#### ProxyHttpApp

Provides the implementation of the service, which returns the status of the backend service and the proxy service itself. `BackendClient` is used to retrieve the status of the backend service.

This is also where the tracing of the application is done, by collecting the timings and logging things such as the span type and the HTTP method. The context is injected into a carrier, and passed along to the backend through `BackendClient`, where a child span is created, and logging of the backend service is done.

### Backend Service

Represents the "internal" service of the system. It exposes the `/status` endpoint which returns the status of the backend service.

The service consists of `BackendHttpServer` and `BackendHttpApp`.

#### BackendApp

To start the service, run:
```bash
sbt "opentracingExample/runMain zio.telemetry.opentracing.example.BackendApp"
```

If the server has started properly, the console outputs:
```bash
running zio.telemetry.opentracing.example.BackendApp
```

#### BackendHttpApp

Provides the implementation of the service, which is to simply return the status of the backend service.

### Status

The `Status` case class has the following definition:

```scala
final case class Status(name: String, status: String)
```

Represents the status of a service.

### Statuses

The `Statuses` case class wraps a list of `Status` values:

```scala
final case class Statuses(data: List[Status])
```

Represents the statuses of a number of services.

### Configuration

Configuration is given in [application.conf](https://github.com/zio/zio-telemetry/blob/82787facf973feeb9c128f21a964fad15d7c591d/opentracing-example/src/main/resources/application.conf).

### Running

After both services are properly started, running the following command:
```bash
curl -X GET http://localhost:8080/statuses
```
should return the following response:
```json
{"data":[{"name":"backend","status":"up"},{"name":"proxy","status":"up"}]}
```

Simultaneously, it will create a trace that is stored in the Jaeger backend.
