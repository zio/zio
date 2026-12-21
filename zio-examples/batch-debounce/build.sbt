scalaVersion   := "2.13.18"
publish / skip := true

// ZIO core: Clock, Console and Schedule
libraryDependencies += "dev.zio" %% "zio" % "2.1.25"
// ZIO Streams: grouped, groupedWithin and debounce
libraryDependencies += "dev.zio" %% "zio-streams" % "2.1.25"
