lazy val threadlocalBridge = RootProject(file("threadlocal-bridge"))

lazy val reloadableServices = RootProject(file("reloadable-services"))

lazy val schedule = RootProject(file("schedule"))

lazy val differCompositionalUpdates = RootProject(file("differ-compositional-updates"))

lazy val scalaNative = RootProject(file("scala-native"))

lazy val jobProcessor = RootProject(file("job-processor"))

lazy val migrateCatsEffect = RootProject(file("migrate-cats-effect"))

lazy val migrateFromMonix = RootProject(file("migrate-from-monix"))

lazy val migrateFromFuture = RootProject(file("migrate-from-future"))

lazy val scalaJs = RootProject(file("scala-js"))

lazy val testAZioApplication = RootProject(file("test-a-zio-application"))

lazy val streamsLargeFile = RootProject(file("streams-large-file"))

lazy val servicesAndLayers = RootProject(file("services-and-layers"))

lazy val parallelWithALimit = RootProject(file("parallel-with-a-limit"))

lazy val backgroundJob = RootProject(file("background-job"))

lazy val rateLimit = RootProject(file("rate-limit"))

lazy val batchDebounce = RootProject(file("batch-debounce"))

lazy val zpool = RootProject(file("zpool"))

lazy val handleErrors = RootProject(file("handle-errors"))

lazy val stm = RootProject(file("stm"))

lazy val root = project
  .in(file("."))
  .settings(publish / skip := true)
  .aggregate(
    threadlocalBridge,
    reloadableServices,
    schedule,
    parallelWithALimit,
    backgroundJob,
    rateLimit,
    batchDebounce,
    zpool,
    differCompositionalUpdates,
    scalaNative,
    migrateCatsEffect,
    jobProcessor,
    migrateFromMonix,
    migrateFromFuture,
    scalaJs,
    streamsLargeFile,
    servicesAndLayers,
    handleErrors,
    stm,
    testAZioApplication
  )
