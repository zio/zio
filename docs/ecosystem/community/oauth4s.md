---
id: oauth4s
title: "oauth4s"
---

[oauth4s](https://oss.sendline.now/oauth4s/) is an OAuth 2.0 and OpenID Connect client for Scala 3. It has a ZIO module, `oauth4s-zio`.

## Introduction

The runtime, the JSON library and the HTTP client are separate modules, each wired in through a `given` import. On ZIO, every call returns a `Task`.

Key features of oauth4s:
- **Every Common Grant** — Authorization code with PKCE by default, client credentials, refresh, the device flow, token exchange, revocation and introspection.
- **OpenID Connect** — Discovery, and ID token verification against the issuer's keys and the nonce of the flow.
- **Eight Providers** — Google, Microsoft, Apple, Facebook, Instagram, Strava, VK ID and X, each returning the tokens and a common `UserProfile`.
- **Your Choice of HTTP Client** — `java.net.http` with no extra dependency, http4s, sttp, or a few lines of your own.
- **Testkit** — `oauth4s-testkit` has an HTTP client that answers from a script and remembers what it was asked.

## Installation

In order to use this library, we need to add the following lines to our `build.sbt` file:

```scala
libraryDependencies ++= Seq(
  "now.sendline" %% "oauth4s-zio"       % "1.0.1",
  "now.sendline" %% "oauth4s-http-jdk"  % "1.0.1",
  "now.sendline" %% "oauth4s-providers" % "1.0.1"
)
```

## Example

In the following example, we sign a user in with Google. `start` gives the URL to send the browser to, and `signedIn` finishes the flow when the browser comes back: it checks the state, exchanges the code with the PKCE verifier, verifies the ID token and reads the profile:

```scala
import zio.Task

import oauth4s.*
import oauth4s.http.HttpClient
import oauth4s.http.jdk.JdkHttpClient
import oauth4s.providers.{Google, Login}

import oauth4s.runtime.zio.ZioInstances.given

object SignIn:
  given HttpClient[Task] = JdkHttpClient[Task]()

  val google   = Google[Task](ClientId("…apps.googleusercontent.com"), ClientSecret("…"))
  val redirect = RedirectUri("https://app.example.com/callback")

  // 1. send the browser to flow.url and keep the flow next to the user's session
  val start: Task[AuthorizationFlow] = google.authorize(redirect)

  // 2. the provider sends the browser back
  def signedIn(flow: AuthorizationFlow, requestUrl: String): Task[Login] =
    google.login(flow, AuthorizationCallback.fromUrl(requestUrl))
```

For the full documentation, see the [oauth4s documentation](https://oss.sendline.now/oauth4s/).
