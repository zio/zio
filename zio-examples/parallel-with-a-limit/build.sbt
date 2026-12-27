scalaVersion   := "2.13.18"
publish / skip := true

// ZIO core: foreachPar, withParallelism, Semaphore
libraryDependencies += "dev.zio" %% "zio" % "2.1.25"
// ZIO Streams: mapZIOPar and mapZIOParUnordered
libraryDependencies += "dev.zio" %% "zio-streams" % "2.1.25"
