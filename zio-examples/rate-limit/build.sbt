scalaVersion   := "2.13.18"
publish / skip := true

// ZIO core: Queue, Schedule, Semaphore and ZLayer for the shared limiter
libraryDependencies += "dev.zio" %% "zio" % "2.1.25"
// ZIO Streams: throttleShape and throttleEnforce
libraryDependencies += "dev.zio" %% "zio-streams" % "2.1.25"
