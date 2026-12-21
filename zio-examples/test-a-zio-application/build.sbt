scalaVersion   := "2.13.18"
publish / skip := true

libraryDependencies += "dev.zio" %% "zio"          % "2.1.25"
libraryDependencies += "dev.zio" %% "zio-test"     % "2.1.25" % Test
libraryDependencies += "dev.zio" %% "zio-test-sbt" % "2.1.25" % Test
