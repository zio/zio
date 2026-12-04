scalaVersion   := "2.13.18"
publish / skip := true

// ZIO core: ZLayer.scoped, forkScoped, repeat and Schedule
libraryDependencies += "dev.zio" %% "zio" % "2.1.25"
