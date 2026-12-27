scalaVersion   := "2.13.18"
publish / skip := true

// ZIO core and ZIO Streams, both at the same version
libraryDependencies += "dev.zio" %% "zio"         % "2.1.25"
libraryDependencies += "dev.zio" %% "zio-streams" % "2.1.25"
