---
id: index
title: "Introduction to Dependency Injection in ZIO"
description: "Explore ZIO's built-in dependency injection system using ZIO Environment and ZLayer for type-safe, composable service management."
keywords:
  - "Dependency Injection"
  - "ZIO Environment"
  - ZLayer
  - "Type-Safe Dependencies"
  - "Service Composition"
  - "Dependency Graph"
  - "Resourceful Dependencies"
---

## What is a Dependency?

When we implement a service, we might need to use other services. So a dependency is just another service that is required to fulfill its functionality. For example, an `Editor` service that formats and compiles code depends on a `Formatter` and a `Compiler` service.

## What is Dependency Injection?

Dependency injection is a pattern for decoupling the usage of dependencies from their actual creation process. In other words, it is a process of injecting dependencies of service from the outside world. The service itself doesn't know how to create its dependencies.

The following example shows an `Editor` service that depends on `Formatter` and `Compiler` services. It doesn't use dependency injection:

```scala mdoc:invisible
import zio._
class Formatter { def format(code: String): UIO[String] = ZIO.succeed(???) }
class Compiler { def compile(code: String): UIO[String] = ZIO.succeed(???) }
```

```scala mdoc:compile-only
import zio._

class Editor {
  private val formatter = new Formatter
  private val compiler = new Compiler

  def formatAndCompile(code: String): UIO[String] =
    formatter.format(code).flatMap(compiler.compile)
}
```

The `Editor` class in the above example is responsible for creating the `Formatter` and `Compiler` services. The client of the `Editor` class doesn't have any control over these services. The client can't use a different implementation for the `Formatter` and `Compiler` services. So it makes it hard to test the `Editor` class.

Let's try to change the above example to use the constructor-based dependency injection pattern:

```scala mdoc:silent:nest
import zio._

class Editor(formatter: Formatter, compiler: Compiler) {
 def formatAndCompile(code: String): UIO[String] = ???
}
```

In this example, the `Editor` service is not responsible for creating its dependencies. Instead, they are expected to be injected from the caller site. The `Editor` service does not know how its dependencies are created, they are just injected into its constructor.

So dependency injection is a very simple concept and can be implemented with simple constructs. In a lot of situations, we are not required to use any tools or frameworks.

In the [motivation page](motivation.md) we explain why applications should use the dependency injection pattern in more detail.

## ZIO's Built-in Dependency Injection

ZIO has a full solution to the dependency injection problem. It provides a built-in approach to dependency injection using the following tools in combination together:

1. **ZIO Environment**

    1. We access services with `ZIO.service`, `ZIO.serviceWith` and `ZIO.serviceWithZIO`, without having any knowledge of how the services are created or implemented. This helps us to decouple our usage of services from the implementation of the services.

       Consequently, all dependencies will be encoded inside the `R` type parameter of our ZIO application. This specifies which services are required to fulfill the application's functionality.

    2. We provide services with `ZIO#provide` and its variants. This is the opposite operation of accessing a service. It allows us to inject all dependencies into the ZIO environment.

2. **ZLayer**— We use layers to create the dependency graph that our application depends on.

We can have dependency injection in four steps:

1. Accessing services from the ZIO environment
2. Writing application logic using services and composing them together
3. Building the dependency graph using manual or automatic layer construction (optional)
4. Providing dependencies to the ZIO environment

We will discuss them in more detail throughout [this page](dependency-injection-in-zio.md).

## ZIO's Dependency Injection Features

Dependency injection in ZIO is very powerful, which increases developer productivity. Let's recap some important features of dependency injection in ZIO:

1. **Composable**

    1. **Composable Environment**— Because of the very composable nature of the `ZIO` data type, its environment type parameter is also composable. So when we compose multiple `ZIO` effects, where each one requires a specific service, we finally get a `ZIO` effect that requires all the required services that each of the composed effects requires. 
  
     For example, if we `zip` two effects of type `ZIO[A, Nothing, Int]` and `ZIO[B, Throwable, String]`, the result of this operation will become `ZIO[A with B, Throwable, (Int, String)]`. The result operation requires both `A` and `B` services.

    2. **Composable Dependencies**— The `ZLayer` is also composable, as well as ZIO's environment type parameter. So we can compose multiple layers to [create a complex dependency graph](building-dependency-graph.md).

2. **Type-Safe**— All the required dependencies should be provided at compile time. If we forget to provide the required services at compile time, we will get a compile error. So if our program compiles successfully, we can be sure that we won't have runtime errors due to missing dependencies.

3. **Effectful**— We build dependency graphs using `ZLayer`. Since `ZLayer` is effectful, we can create a dependency graph in an effectful way.

4. **Resourceful**— It also helps us to have resourceful dependencies, where we can manage the creation and release phases of the dependencies.

5. **Parallelism**— Layers that do not depend on each other are built in parallel; a layer is built after the layers it depends on.

## Other Frameworks

Using `ZLayer` along with the ZIO environment to use dependency injection is optional. While we encourage users to use ZIO's idiomatic dependency injection, it is not mandatory.

We can still use other DI solutions. Here are some other options:
- [Guice](https://github.com/google/guice)
- [izumi distage](https://izumi.7mind.io/distage/index.html)
- [MacWire](https://github.com/softwaremill/macwire)

## See Also

- [ZLayer](../contextual/zlayer.md) — the constructors and operators of `ZLayer`, such as `ZLayer.fromFunction`, `launch`, `orElse`, `retry` and `tap`.
- [Automatic ZLayer Derivation](../contextual/automatic-zlayer-derivation.md) — write a layer for a class with `ZLayer.derive`.
- [ZEnvironment](../contextual/zenvironment.md) — the type-level map that holds the services.
- [Reloadable Services](../service-pattern/reloadable-services.md) — services that can be reloaded while the application runs.
